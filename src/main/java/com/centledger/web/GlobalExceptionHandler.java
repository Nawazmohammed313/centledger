package com.centledger.web;

import com.centledger.resilience.ParserUnavailableException;
import com.centledger.service.LedgerService.UnbalancedPostingException;
import com.centledger.web.ApiDtos.ErrorResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Error handling: every failure is a structured JSON error, never a stack trace. 400 = caller error
 * (validation, unbalanced posting), 404 = not found in this tenant, 409 = idempotency/state
 * conflict. Unexpected errors are 500 with no internal detail leaked.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

  @ExceptionHandler(UnbalancedPostingException.class)
  public ResponseEntity<ErrorResponse> unbalanced(UnbalancedPostingException e) {
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .body(new ErrorResponse("unbalanced_posting", e.getMessage()));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  public ResponseEntity<ErrorResponse> badRequest(IllegalArgumentException e) {
    return ResponseEntity.status(HttpStatus.BAD_REQUEST)
        .body(new ErrorResponse("bad_request", e.getMessage()));
  }

  @ExceptionHandler(IllegalStateException.class)
  public ResponseEntity<ErrorResponse> conflict(IllegalStateException e) {
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .body(new ErrorResponse("conflict", e.getMessage()));
  }

  @ExceptionHandler(ParserUnavailableException.class)
  public ResponseEntity<ErrorResponse> parserUnavailable(ParserUnavailableException e) {
    // 503, not 500: the API is up; the downstream parser is not.
    // Parse/match are operator tools, never billing writes, so the
    // caller degrades (retry later) instead of treating this as a
    // billing failure.
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(new ErrorResponse("parser_unavailable", e.getMessage()));
  }
}
