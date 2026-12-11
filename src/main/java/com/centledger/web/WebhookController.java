package com.centledger.web;

import com.centledger.service.StripeWebhookService;
import com.centledger.service.metrics.CentledgerMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Stripe webhook endpoint. Always returns 200 for a verified event — including duplicates — because
 * Stripe retries any non-2xx response, and a retry must never double-process. A duplicate of an
 * already-processed event replays the saved response body from the idempotency table (ADR-0013), so
 * Stripe sees exactly what it saw the first time. A failed signature returns 400. See
 * StripeWebhookService for the claim-then-dispatch order. Outcomes are recorded in {@link
 * CentledgerMetrics} by Stripe event type (a bounded set) and outcome, for the webhook alert rules.
 */
@RestController
@RequestMapping("/api/v1/webhooks")
@Tag(name = "Webhooks")
public class WebhookController {

  private final StripeWebhookService webhooks;
  private final CentledgerMetrics metrics;
  private final ObjectMapper mapper;

  public WebhookController(
      StripeWebhookService webhooks, CentledgerMetrics metrics, ObjectMapper mapper) {
    this.webhooks = webhooks;
    this.metrics = metrics;
    this.mapper = mapper;
  }

  @Operation(
      summary = "Stripe webhook receiver",
      description =
          "Public (no JWT) — authenticated by the Stripe-Signature header "
              + "instead (HMAC, STRIPE_WEBHOOK_SECRET). Always returns 200 for a "
              + "verified event, including duplicates, because Stripe retries any "
              + "non-2xx response and a retry must never double-process. A failed "
              + "signature returns 400. The raw JSON body must be sent verbatim — "
              + "the signature covers the exact bytes.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description =
            "Event accepted: {\"outcome\": \"PROCESSED\" | \"DUPLICATE_SKIPPED\" | \"FAILED\"}"),
    @ApiResponse(responseCode = "400", description = "Signature verification failed")
  })
  @PostMapping("/stripe")
  public ResponseEntity<String> stripe(
      @RequestBody String payload,
      @Parameter(
              name = "Stripe-Signature",
              in = ParameterIn.HEADER,
              required = true,
              description =
                  "Stripe signature header (t=<timestamp>,v1=<hmac>). "
                      + "Verified against STRIPE_WEBHOOK_SECRET.",
              example = "t=1765234567,v1=5257a869e7ecebeda32affa62cdca3fa51cad7e77a0a9d161c")
          @RequestHeader("Stripe-Signature")
          String sigHeader) {
    try {
      StripeWebhookService.Outcome outcome = webhooks.handle(payload, sigHeader);
      metrics.webhook(eventTypeOf(payload), outcome.name());
      if (outcome == StripeWebhookService.Outcome.DUPLICATE_SKIPPED) {
        // Replay the saved response, if the first delivery recorded one.
        // A duplicate of a failed event has no saved response and gets the
        // standard duplicate body instead (it is never replayed as a success).
        String eventId = eventIdOf(payload);
        if (eventId != null) {
          String saved = webhooks.savedResponse(eventId).orElse(null);
          if (saved != null) {
            return ResponseEntity.ok(saved);
          }
        }
      }
      return ResponseEntity.ok("{\"outcome\":\"" + outcome + "\"}");
    } catch (IllegalArgumentException e) {
      metrics.webhook(eventTypeOf(payload), "SIGNATURE_FAILED");
      return ResponseEntity.badRequest().body("{\"error\":\"signature verification failed\"}");
    }
  }

  /** Best-effort event id for the replay lookup only; never trusted for dispatch. */
  private String eventIdOf(String payload) {
    try {
      String id = mapper.readTree(payload).path("id").asText(null);
      return id == null || id.isBlank() ? null : id;
    } catch (Exception e) {
      return null;
    }
  }

  /** Best-effort event type for metrics only; never trusted for dispatch. */
  private String eventTypeOf(String payload) {
    try {
      String type = mapper.readTree(payload).path("type").asText(null);
      return type == null || type.isBlank() ? "unknown" : type;
    } catch (Exception e) {
      return "unknown";
    }
  }
}
