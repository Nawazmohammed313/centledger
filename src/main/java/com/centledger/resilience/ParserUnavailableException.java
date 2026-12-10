package com.centledger.resilience;

/**
 * Thrown when the invoice-parser service cannot be reached (timeout, 5xx after retries, or circuit
 * breaker open). The parser is never on a billing write path, so callers degrade — parse/match
 * endpoints return 503 — instead of failing billing. Mapped to HTTP 503 by {@code
 * GlobalExceptionHandler}.
 */
public class ParserUnavailableException extends RuntimeException {

  public ParserUnavailableException(String message) {
    super(message);
  }

  public ParserUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
