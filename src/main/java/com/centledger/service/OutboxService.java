package com.centledger.service;

import com.centledger.model.OutboxEvent;
import com.centledger.repository.Repositories.OutboxEventRepository;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/**
 * Stages billing domain events in the transactional outbox (ADR-0005).
 *
 * <p>Call this from inside the business transaction that makes the change the event describes — the
 * outbox row then commits or rolls back atomically with the business row, which is the whole point:
 * no dual-write window, no lost events. The relay ({@link OutboxRelay}) publishes staged rows to
 * Kafka afterwards. If called outside a transaction the row is still persisted (Spring Data opens
 * its own transaction), but atomicity with the business change is then the caller's responsibility
 * — do not do that for money or subscription state changes.
 *
 * <p>The envelope carries the request's correlation id (from the MDC, set by the correlation
 * filter) so one id follows the event from the REST call that caused it into every downstream
 * consumer.
 */
@Service
public class OutboxService {

  private final OutboxEventRepository outbox;

  public OutboxService(OutboxEventRepository outbox) {
    this.outbox = outbox;
  }

  /**
   * Stages one event. {@code partitionKey} is the Kafka record key — the tenant id, so per-tenant
   * ordering holds. Returns the event id (the consumer deduplication key).
   */
  public String stage(
      UUID tenantId,
      String topic,
      String partitionKey,
      String aggregateId,
      String eventType,
      String payload) {
    return stageWithEventId(
        tenantId,
        topic,
        partitionKey,
        aggregateId,
        eventType,
        UUID.randomUUID().toString(),
        payload);
  }

  /**
   * Stages one event with a caller-supplied event id. The publisher uses this so the id inside the
   * Kafka envelope is the same id consumers deduplicate on — the envelope id and the outbox row id
   * must never differ.
   */
  public String stageWithEventId(
      UUID tenantId,
      String topic,
      String partitionKey,
      String aggregateId,
      String eventType,
      String eventId,
      String payload) {
    String correlationId = MDC.get("correlationId");
    OutboxEvent event =
        new OutboxEvent(
            tenantId, topic, eventId, partitionKey, aggregateId, eventType, payload, correlationId);
    outbox.save(event);
    return eventId;
  }
}
