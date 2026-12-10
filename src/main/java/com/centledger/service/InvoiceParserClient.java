package com.centledger.service;

import com.centledger.resilience.ParserUnavailableException;
import com.centledger.resilience.ServiceCircuitBreaker;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * API → invoice-parser client (ADR-0008).
 *
 * <p>The parser is a separate, stateless, CPU-bound service. This client is the API's only way of
 * calling it, and it is never on a billing write path: parse/match are operator actions, and when
 * the parser is down they degrade to 503 instead of blocking billing.
 *
 * <p>Resilience, in order:
 *
 * <ol>
 *   <li>Circuit breaker first: while OPEN, fail fast without a network call ({@link
 *       ParserUnavailableException}).
 *   <li>Timeouts: connect 1 s, read 5 s by default — parsing is CPU-bound, so the read timeout is
 *       longer than a data lookup's would be.
 *   <li>Retries: at most {@code maxRetries} retries, exponential backoff with jitter, on 5xx / I-O
 *       failures only. 4xx is a caller error and is never retried — including the parser's 413 for
 *       oversize input, which a retry cannot fix. Retries are safe because the parser is stateless:
 *       a retry recomputes, it never double-applies.
 *   <li>Size guard: text/CSV over {@value #MAX_INPUT_CHARS} characters is rejected before sending
 *       (the parser enforces the same limit with 413).
 *   <li>One breaker outcome per logical call: success resets the breaker, exhaustion trips it.
 *       Individual attempts do not.
 * </ol>
 *
 * <p>No new dependency: {@link RestClient} with a {@link SimpleClientHttpRequestFactory} (JDK HTTP
 * client underneath) is all this needs. Configuration comes from {@code centledger.parser.*} in
 * {@code application.yml} (env overridable).
 *
 * <p>DTOs use snake_case record components so Jackson maps the parser's JSON field-for-field with
 * no annotations (the same convention meterflow uses for its Kafka payloads).
 */
@Component
public class InvoiceParserClient {

  /** Maximum input the client will send; the parser enforces the same limit. */
  static final int MAX_INPUT_CHARS = 1_000_000;

  /** Parsed invoice, as returned by the parser (see invoice-parser/app/parser.py). */
  public record ParsedInvoiceDto(
      String invoice_number,
      String vendor,
      Long amount_cents,
      String currency,
      String invoice_date,
      String subscription_id,
      List<String> exceptions) {}

  /** Ledger entry reference, as sent to the parser's /match endpoint. */
  public record LedgerEntryRefDto(
      String invoice_number, long amount_cents, String currency, String posting_id) {}

  /** One match outcome: exact match or an exception for human review. */
  public record MatchResultDto(
      ParsedInvoiceDto invoice, boolean matched, String matched_posting_id, String reason) {}

  /** /match response: matches and exceptions, never an auto-post. */
  public record MatchResponseDto(List<MatchResultDto> results, int matched, int exceptions) {}

  private static final Logger log = LoggerFactory.getLogger(InvoiceParserClient.class);

  private final RestClient restClient;
  private final ServiceCircuitBreaker breaker;
  private final int maxRetries;
  private final long backoffBaseMillis;

  public InvoiceParserClient(
      @Value("${centledger.parser.base-url:http://localhost:8000}") String baseUrl,
      @Value("${centledger.parser.connect-timeout-ms:1000}") int connectTimeoutMs,
      @Value("${centledger.parser.read-timeout-ms:5000}") int readTimeoutMs,
      @Value("${centledger.parser.max-retries:2}") int maxRetries,
      @Value("${centledger.parser.breaker.failure-threshold:5}") int failureThreshold,
      @Value("${centledger.parser.breaker.open-seconds:30}") long openSeconds) {
    this(
        baseUrl,
        connectTimeoutMs,
        readTimeoutMs,
        maxRetries,
        new ServiceCircuitBreaker(failureThreshold, Duration.ofSeconds(openSeconds)),
        100L);
  }

  /** Test / standalone constructor: every knob is explicit, no Spring. */
  InvoiceParserClient(
      String baseUrl,
      int connectTimeoutMs,
      int readTimeoutMs,
      int maxRetries,
      ServiceCircuitBreaker breaker,
      long backoffBaseMillis) {
    if (baseUrl == null || baseUrl.isBlank()) {
      throw new IllegalArgumentException("parser base-url must not be blank");
    }
    if (maxRetries < 0) {
      throw new IllegalArgumentException("maxRetries must be >= 0");
    }
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
    factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
    this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    this.breaker = breaker;
    this.maxRetries = maxRetries;
    this.backoffBaseMillis = backoffBaseMillis;
  }

  public ParsedInvoiceDto parseText(String text) {
    requireInput(text, "text");
    return post("/parse/text", Map.of("text", text), ParsedInvoiceDto.class);
  }

  public List<ParsedInvoiceDto> parseCsv(String csv) {
    requireInput(csv, "csv");
    ParsedInvoiceDto[] parsed = post("/parse/csv", Map.of("csv", csv), ParsedInvoiceDto[].class);
    return parsed == null ? List.of() : List.of(parsed);
  }

  public MatchResponseDto match(
      List<ParsedInvoiceDto> invoices, List<LedgerEntryRefDto> ledgerEntries) {
    if (invoices == null || invoices.isEmpty()) {
      throw new IllegalArgumentException("invoices must not be empty");
    }
    return post(
        "/match",
        Map.of(
            "invoices",
            invoices,
            "ledger_entries",
            ledgerEntries == null ? List.of() : ledgerEntries),
        MatchResponseDto.class);
  }

  /** Visible for health/metrics: is the downstream currently trusted? */
  public ServiceCircuitBreaker.State getCircuitState() {
    return breaker.getState();
  }

  private void requireInput(String input, String field) {
    if (input == null || input.isBlank()) {
      throw new IllegalArgumentException(field + " must not be blank");
    }
    if (input.length() > MAX_INPUT_CHARS) {
      throw new IllegalArgumentException(
          field + " exceeds the " + MAX_INPUT_CHARS + "-character parser limit");
    }
  }

  private <T> T post(String path, Object body, Class<T> responseType) {
    if (!breaker.allowRequest()) {
      throw new ParserUnavailableException(
          "invoice-parser circuit breaker is open (state=" + breaker.getState() + ")");
    }
    Exception lastFailure = null;
    for (int attempt = 0; attempt <= maxRetries; attempt++) {
      try {
        T result = restClient.post().uri(path).body(body).retrieve().body(responseType);
        breaker.recordSuccess();
        return result;
      } catch (HttpClientErrorException e) {
        // 4xx: our request is wrong (including 413 oversize).
        // Retrying the same request cannot help; do not count
        // it against the breaker as a service failure either —
        // the service answered.
        throw new IllegalArgumentException(
            "invoice-parser rejected the request: HTTP " + e.getStatusCode(), e);
      } catch (HttpServerErrorException | ResourceAccessException e) {
        lastFailure = e;
        log.warn(
            "Invoice-parser call to {} failed (attempt {}/{}): {}",
            path,
            attempt + 1,
            maxRetries + 1,
            e.toString());
        if (attempt < maxRetries) {
          sleepWithBackoff(attempt);
        }
      }
    }
    breaker.recordFailure();
    throw new ParserUnavailableException(
        "invoice-parser unavailable after " + (maxRetries + 1) + " attempt(s)", lastFailure);
  }

  private void sleepWithBackoff(int attempt) {
    // Exponential backoff with full jitter: base * 2^attempt, then a
    // uniform draw in [0, that]. Jitter keeps a fleet of callers
    // from retrying in lockstep after the same outage.
    long ceiling = backoffBaseMillis * (1L << attempt);
    long sleepMs = ThreadLocalRandom.current().nextLong(ceiling + 1);
    try {
      Thread.sleep(sleepMs);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ParserUnavailableException("interrupted while backing off", e);
    }
  }
}
