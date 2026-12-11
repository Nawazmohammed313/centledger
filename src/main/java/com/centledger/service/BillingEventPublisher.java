package com.centledger.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/**
 * Publishes billing domain events — via the transactional outbox (ADR-0005, implemented Dec 2026;
 * ADR-0007).
 *
 * <p>Before Dec 2026 this class sent straight to Kafka, which was a dual write: a crash between the
 * Postgres commit and the Kafka send could lose an event. It now only <em>stages</em> the event
 * row, in the caller's transaction, through {@link OutboxService}; the {@link OutboxRelay}
 * publishes staged rows to Kafka afterwards. The public API is unchanged, so existing callers did
 * not need to change — only the durability guarantee did.
 *
 * <p>The event key is the tenant id, so all events for one tenant land on the same partition
 * (ordering per tenant). The event id is a UUID carried in the payload so consumers can
 * deduplicate; it is generated here, once, so the id in the envelope is the id in the outbox row.
 * The envelope also carries the request's {@code correlationId} from the MDC, so one id follows the
 * event from the REST call that caused it into every downstream consumer. Delivery is
 * at-least-once; consumers must be idempotent (they are — see StripeWebhookService and the ledger
 * idempotency keys).
 */
@Service
public class BillingEventPublisher {

  private static final Logger log = LoggerFactory.getLogger(BillingEventPublisher.class);

  public static final String TOPIC_SUBSCRIPTION_EVENTS = "centledger.subscription-events.v1";
  public static final String TOPIC_LEDGER_POSTINGS = "centledger.ledger-postings.v1";
  public static final String TOPIC_INVOICE_EVENTS = "centledger.invoice-events.v1";
  public static final String TOPIC_DLQ = "centledger.dlq.v1";

  private final OutboxService outbox;
  private final ObjectMapper mapper;

  public BillingEventPublisher(OutboxService outbox, ObjectMapper mapper) {
    this.outbox = outbox;
    this.mapper = mapper;
  }

  public void publishSubscriptionEvent(
      UUID tenantId, String eventType, UUID subscriptionId, Map<String, Object> payload) {
    publish(
        TOPIC_SUBSCRIPTION_EVENTS,
        tenantId,
        eventType,
        subscriptionId,
        Map.of("subscriptionId", subscriptionId.toString(), "data", payload));
  }

  public void publishLedgerPosting(UUID tenantId, UUID postingId, long amountCents) {
    publish(
        TOPIC_LEDGER_POSTINGS,
        tenantId,
        "ledger.posting.created",
        postingId,
        Map.of("postingId", postingId.toString(), "amountCents", amountCents));
  }

  public void publishInvoiceEvent(
      UUID tenantId, String eventType, UUID invoiceId, Map<String, Object> payload) {
    publish(
        TOPIC_INVOICE_EVENTS,
        tenantId,
        eventType,
        invoiceId,
        Map.of("invoiceId", invoiceId.toString(), "data", payload));
  }

  private void publish(
      String topic, UUID tenantId, String eventType, UUID aggregateId, Map<String, Object> data) {
    try {
      String eventId = UUID.randomUUID().toString();
      // LinkedHashMap, not Map.of: correlationId is null when the publisher
      // is called outside an HTTP request (a scheduled job), and Map.of
      // rejects null values. An absent correlation id is recorded as null
      // in the JSON rather than failing the stage.
      java.util.Map<String, Object> envelope = new java.util.LinkedHashMap<>();
      envelope.put("eventId", eventId);
      envelope.put("eventType", eventType);
      envelope.put("tenantId", tenantId.toString());
      envelope.put("correlationId", MDC.get("correlationId"));
      envelope.put("occurredAt", java.time.Instant.now().toString());
      envelope.put("data", data);
      String payload = mapper.writeValueAsString(envelope);
      outbox.stageWithEventId(
          tenantId,
          topic,
          tenantId.toString(),
          aggregateId.toString(),
          eventType,
          eventId,
          payload);
      log.debug("Staged {} event {} for tenant {} in outbox", eventType, eventId, tenantId);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("failed to serialise billing event", e);
    }
  }
}
