package com.centledger.service;

import com.centledger.model.Invoice;
import com.centledger.model.SubscriptionStatus;
import com.centledger.model.WebhookEvent;
import com.centledger.repository.InvoiceRepository;
import com.centledger.repository.SubscriptionRepository;
import com.centledger.repository.WebhookEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.net.Webhook;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stripe webhook handling — the idempotency core of this project.
 *
 * <p>Order of operations (do not reorder): 1. Verify the Stripe signature with the endpoint secret.
 * An unverified payload is rejected before anything is parsed or stored. 2. Replay check: if the
 * event id already has a saved response in the idempotency table (ADR-0013), return
 * DUPLICATE_SKIPPED — the controller replays the saved response body verbatim. 3. Claim the event
 * id: insert a WebhookEvent row keyed by Stripe event id. If the row already exists, this is a
 * duplicate / retry — return DUPLICATE_SKIPPED and do nothing else. The unique primary key is the
 * guard; Redis (see IdempotencyService) is a fast-path cache only. 4. Dispatch on event type.
 * Handlers are written to be safe if run twice anyway (they look up by Stripe id and update, never
 * append blindly), because "at-least-once" delivery is the Stripe contract. 5. Out-of-order
 * delivery: each handler only moves a subscription forward if the event's Stripe `created`
 * timestamp is newer than the last one applied (stored on the subscription row via updatedAt
 * comparison in the reconciler). A stale event is recorded and skipped. 6. On success the response
 * is recorded in the idempotency table, in the same transaction as the dispatch, so a later
 * duplicate replays it. On handler failure the row stays FAILED with the error message, and no
 * idempotency response is recorded — the DLQ/replay runbook (docs/runbooks/dlq-replay.md) can retry
 * it from the stored event id once the claim is cleared — never by re-charging the customer. A
 * failed event is never replayed as if it had succeeded.
 *
 * <p>Stripe test mode only. No live keys are accepted by configuration validation in StripeConfig.
 */
@Service
public class StripeWebhookService {

  public enum Outcome {
    PROCESSED,
    DUPLICATE_SKIPPED,
    FAILED
  }

  /**
   * Out-of-order slack: an event is stale only when its Stripe {@code created} timestamp is more
   * than this many seconds older than our last write. Clock skew and near-simultaneous events must
   * not drop a legitimate update.
   */
  static final long STALE_EVENT_TOLERANCE_SECONDS = 5;

  /** Idempotency scope for Stripe webhook deliveries (ADR-0013); key = Stripe event id. */
  static final String IDEMPOTENCY_SCOPE = "stripe-webhook";

  private final WebhookEventRepository webhookEvents;
  private final SubscriptionRepository subscriptions;
  private final InvoiceRepository invoices;
  private final DunningService dunning;
  private final IdempotencyStore idempotency;
  private final ObjectMapper mapper;
  private final String webhookSecret;

  public StripeWebhookService(
      WebhookEventRepository webhookEvents,
      SubscriptionRepository subscriptions,
      InvoiceRepository invoices,
      DunningService dunning,
      IdempotencyStore idempotency,
      ObjectMapper mapper,
      @Value("${stripe.webhook-secret:}") String webhookSecret) {
    this.webhookEvents = webhookEvents;
    this.subscriptions = subscriptions;
    this.invoices = invoices;
    this.dunning = dunning;
    this.idempotency = idempotency;
    this.mapper = mapper;
    this.webhookSecret = webhookSecret;
  }

  /**
   * Verify signature, claim the event id, dispatch. Returns the outcome so the controller can
   * always answer Stripe with 200 for duplicates (Stripe retries anything else) and 200/400 as
   * documented. The saved response for a duplicate, if one was recorded, is available from {@link
   * #savedResponse(String)} — the controller replays it verbatim.
   */
  @Transactional
  public Outcome handle(String payload, String sigHeader) {
    com.stripe.model.Event event;
    try {
      event = Webhook.constructEvent(payload, sigHeader, webhookSecret);
    } catch (SignatureVerificationException e) {
      throw new IllegalArgumentException("stripe signature verification failed", e);
    }
    if (idempotency.find(IDEMPOTENCY_SCOPE, event.getId()).isPresent()) {
      return Outcome.DUPLICATE_SKIPPED;
    }
    if (webhookEvents.existsById(event.getId())) {
      return Outcome.DUPLICATE_SKIPPED;
    }
    WebhookEvent record =
        new WebhookEvent(
            event.getId(), event.getType(), event.getCreated() == null ? null : event.getCreated());
    webhookEvents.save(record);
    try {
      JsonNode data = mapper.readTree(payload).path("data").path("object");
      dispatch(event.getType(), data, event.getCreated());
      record.markProcessed();
      idempotency.recordRetained(
          IDEMPOTENCY_SCOPE, event.getId(), null, 200, "{\"outcome\":\"PROCESSED\"}");
      return Outcome.PROCESSED;
    } catch (Exception e) {
      record.setStatus(WebhookEvent.ProcessingStatus.FAILED);
      record.setErrorMessage(e.getMessage());
      webhookEvents.save(record);
      return Outcome.FAILED;
    }
  }

  /**
   * The response body saved when this event was first processed, if any. A duplicate delivery
   * replays it verbatim instead of re-running the handler.
   */
  @Transactional(readOnly = true)
  public Optional<String> savedResponse(String eventId) {
    return idempotency.savedResponseBody(IDEMPOTENCY_SCOPE, eventId);
  }

  private void dispatch(String type, JsonNode object, Long stripeCreated) {
    switch (type) {
      case "invoice.payment_succeeded" -> handleInvoicePaid(object);
      case "invoice.payment_failed" -> handleInvoiceFailed(object);
      case "customer.subscription.updated", "customer.subscription.deleted" ->
          handleSubscriptionChanged(object, stripeCreated);
      default -> {
        /* Unknown event types are recorded, not failed. */
      }
    }
  }

  private void handleInvoicePaid(JsonNode invoice) {
    String stripeInvoiceId = invoice.path("id").asText(null);
    if (stripeInvoiceId == null) return;
    Optional<Invoice> found = invoices.findByStripeInvoiceId(stripeInvoiceId);
    if (found.isEmpty()) return; // invoice not yet synced; drift report will catch it
    Invoice inv = found.get();
    if (inv.getStatus() == Invoice.Status.PAID) return; // already applied — idempotent
    long amountPaid = invoice.path("amount_paid").asLong(inv.getAmountCents());
    String stripeCurrency = invoice.path("currency").asText(null);
    PaymentApplication application =
        applyPayment(inv.getAmountCents(), amountPaid, inv.getCurrency(), stripeCurrency);
    if (!application.shouldApply()) return; // currency mismatch: leave for drift review
    inv.setAmountPaidCents(application.amountPaidCents());
    if (application.fullyPaid()) {
      inv.setStatus(Invoice.Status.PAID);
    }
    // Partial payment: amount recorded, status stays OPEN until the
    // remainder arrives. The invoice is never marked PAID on a partial.
    invoices.save(inv);
    if (!application.fullyPaid()) return;
    String stripeSubId = invoice.path("subscription").asText(null);
    if (stripeSubId != null) {
      subscriptions
          .findByStripeSubscriptionId(stripeSubId)
          .ifPresent(
              sub -> {
                if (sub.getStatus() == SubscriptionStatus.DUNNING
                    || sub.getStatus() == SubscriptionStatus.PAST_DUE) {
                  dunning.recordRecovery(sub.getTenantId(), sub);
                }
              });
    }
  }

  /**
   * Pure payment-application decision, unit-testable without Stripe. Stripe's {@code amount_paid}
   * is cumulative for the invoice.
   */
  record PaymentApplication(long amountPaidCents, boolean fullyPaid, boolean shouldApply) {}

  static PaymentApplication applyPayment(
      long amountCents, long amountPaidCents, String invoiceCurrency, String stripeCurrency) {
    if (stripeCurrency != null && !stripeCurrency.equalsIgnoreCase(invoiceCurrency)) {
      // A EUR payment never settles a USD invoice, even for the same number.
      return new PaymentApplication(amountPaidCents, false, false);
    }
    if (amountCents == 0) {
      // Zero-amount invoice: $0 paid is fully paid.
      return new PaymentApplication(0, true, true);
    }
    return new PaymentApplication(amountPaidCents, amountPaidCents >= amountCents, true);
  }

  private void handleInvoiceFailed(JsonNode invoice) {
    String stripeInvoiceId = invoice.path("id").asText(null);
    String stripeSubId = invoice.path("subscription").asText(null);
    if (stripeSubId == null) return;
    subscriptions
        .findByStripeSubscriptionId(stripeSubId)
        .ifPresent(
            sub -> {
              // A canceled subscription cannot enter dunning: the failure belongs
              // to an invoice from before cancellation and must not resurrect it.
              if (sub.getStatus() == SubscriptionStatus.CANCELED
                  || sub.getStatus() == SubscriptionStatus.INCOMPLETE_EXPIRED) {
                return;
              }
              UUID invoiceId =
                  stripeInvoiceId == null
                      ? null
                      : invoices
                          .findByStripeInvoiceId(stripeInvoiceId)
                          .map(Invoice::getId)
                          .orElse(null);
              dunning.recordFailure(
                  sub.getTenantId(),
                  sub,
                  invoiceId,
                  "invoice.payment_failed for " + stripeInvoiceId,
                  Instant.now());
            });
  }

  private void handleSubscriptionChanged(JsonNode sub, Long stripeCreated) {
    String stripeSubId = sub.path("id").asText(null);
    if (stripeSubId == null) return;
    subscriptions
        .findByStripeSubscriptionId(stripeSubId)
        .ifPresent(
            local -> {
              // Out-of-order guard: ignore an event older than the last applied one.
              // Stripe `created` is epoch seconds; updatedAt is our last-write time.
              if (isStaleEvent(stripeCreated, local.getUpdatedAt())) {
                return;
              }
              String stripeStatus = sub.path("status").asText(null);
              if (stripeStatus != null) {
                local.setStatus(mapStripeStatus(stripeStatus));
                local.touch();
                subscriptions.save(local);
              }
            });
  }

  /**
   * Out-of-order test: an event is stale when its Stripe {@code created} timestamp is more than
   * {@link #STALE_EVENT_TOLERANCE_SECONDS} older than our last write. A null {@code created} is
   * never treated as stale (old events without a timestamp are processed, not dropped).
   */
  static boolean isStaleEvent(Long stripeCreated, Instant updatedAt) {
    if (stripeCreated == null || updatedAt == null) return false;
    return Instant.ofEpochSecond(stripeCreated)
        .isBefore(updatedAt.minusSeconds(STALE_EVENT_TOLERANCE_SECONDS));
  }

  static SubscriptionStatus mapStripeStatus(String stripeStatus) {
    return switch (stripeStatus) {
      case "trialing" -> SubscriptionStatus.TRIALING;
      case "active" -> SubscriptionStatus.ACTIVE;
      case "past_due" -> SubscriptionStatus.PAST_DUE;
      case "unpaid" -> SubscriptionStatus.UNPAID;
      case "canceled" -> SubscriptionStatus.CANCELED;
      case "incomplete" -> SubscriptionStatus.INCOMPLETE;
      case "incomplete_expired" -> SubscriptionStatus.INCOMPLETE_EXPIRED;
        // Unknown status: fail loudly (the webhook row goes FAILED for the
        // DLQ runbook) instead of guessing PAST_DUE, which would put a
        // healthy subscription into dunning on a future Stripe status.
      default ->
          throw new IllegalArgumentException("unknown Stripe subscription status: " + stripeStatus);
    };
  }
}
