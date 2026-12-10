package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.resilience.ParserUnavailableException;
import com.centledger.resilience.ServiceCircuitBreaker;
import com.centledger.resilience.ServiceCircuitBreaker.State;
import com.centledger.service.InvoiceParserClient.ParsedInvoiceDto;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * InvoiceParserClient against a real local HTTP server (JDK built-in {@link HttpServer}, no mocks
 * of the HTTP layer and no parser process needed). Written in a VM without Java/Maven — run {@code
 * mvn test} before claiming a green build.
 */
class InvoiceParserClientTest {

  private HttpServer server;
  private String baseUrl;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    server.start();
  }

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  private static void respond(com.sun.net.httpserver.HttpExchange ex, int status, String body)
      throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().set("Content-Type", "application/json");
    ex.sendResponseHeaders(status, bytes.length);
    try (OutputStream out = ex.getResponseBody()) {
      out.write(bytes);
    }
  }

  private InvoiceParserClient client(int maxRetries) {
    return new InvoiceParserClient(
        baseUrl, 1000, 5000, maxRetries, new ServiceCircuitBreaker(5, Duration.ofSeconds(30)), 1L);
  }

  @Test
  void parseTextReturnsFields() throws IOException {
    server.createContext(
        "/parse/text",
        ex ->
            respond(
                ex,
                200,
                "{\"invoice_number\":\"INV-1\",\"vendor\":\"Acme\",\"amount_cents\":4999,"
                    + "\"currency\":\"USD\",\"invoice_date\":\"2026-12-01\","
                    + "\"subscription_id\":null,\"exceptions\":[]}"));
    ParsedInvoiceDto parsed = client(0).parseText("Invoice INV-1 $49.99");
    assertEquals("INV-1", parsed.invoice_number());
    assertEquals(4999L, parsed.amount_cents());
    assertEquals("USD", parsed.currency());
    assertTrue(parsed.exceptions().isEmpty());
  }

  @Test
  void transient500IsRetriedThenSucceeds() throws IOException {
    AtomicInteger calls = new AtomicInteger();
    server.createContext(
        "/parse/text",
        ex -> {
          if (calls.incrementAndGet() == 1) {
            respond(ex, 500, "boom");
          } else {
            respond(
                ex,
                200,
                "{\"invoice_number\":\"INV-1\",\"vendor\":null,\"amount_cents\":100,"
                    + "\"currency\":\"USD\",\"invoice_date\":null,"
                    + "\"subscription_id\":null,\"exceptions\":[]}");
          }
        });
    assertEquals("INV-1", client(2).parseText("Invoice INV-1 $1.00").invoice_number());
    assertEquals(2, calls.get());
  }

  @Test
  void persistent500TripsBreakerAndThrowsUnavailable() throws IOException {
    AtomicInteger calls = new AtomicInteger();
    server.createContext(
        "/parse/text",
        ex -> {
          calls.incrementAndGet();
          respond(ex, 500, "boom");
        });
    InvoiceParserClient c =
        new InvoiceParserClient(
            baseUrl, 1000, 5000, 1, new ServiceCircuitBreaker(1, Duration.ofSeconds(30)), 1L);
    assertThrows(ParserUnavailableException.class, () -> c.parseText("Invoice INV-1 $1.00"));
    assertEquals(2, calls.get()); // initial + 1 retry, then give up
    assertEquals(State.OPEN, c.getCircuitState());
    // Breaker open: no further network call is made.
    assertThrows(ParserUnavailableException.class, () -> c.parseText("Invoice INV-1 $1.00"));
    assertEquals(2, calls.get());
  }

  @Test
  void oversizeInputIsRejectedClientSideWithoutNetworkCall() throws IOException {
    AtomicInteger calls = new AtomicInteger();
    server.createContext(
        "/",
        ex -> {
          calls.incrementAndGet();
          respond(ex, 200, "{}");
        });
    String huge = "x".repeat(InvoiceParserClient.MAX_INPUT_CHARS + 1);
    assertThrows(IllegalArgumentException.class, () -> client(0).parseText(huge));
    assertEquals(0, calls.get());
  }

  @Test
  void parser413IsNotRetried() throws IOException {
    AtomicInteger calls = new AtomicInteger();
    server.createContext(
        "/parse/text",
        ex -> {
          calls.incrementAndGet();
          respond(ex, 413, "too large");
        });
    assertThrows(IllegalArgumentException.class, () -> client(2).parseText("Invoice INV-1"));
    assertEquals(1, calls.get());
  }

  @Test
  void serverDownIsUnavailableNotARawTransportException() {
    // Point at a port nothing listens on: connection refused must
    // surface as ParserUnavailableException (503 upstream), never
    // as a raw ResourceAccessException leaking to callers.
    InvoiceParserClient c =
        new InvoiceParserClient(
            "http://127.0.0.1:1",
            200,
            200,
            0,
            new ServiceCircuitBreaker(5, Duration.ofSeconds(30)),
            1L);
    ParserUnavailableException e =
        assertThrows(ParserUnavailableException.class, () -> c.parseText("Invoice INV-1 $1.00"));
    assertTrue(e.getMessage().contains("unavailable"));
  }
}
