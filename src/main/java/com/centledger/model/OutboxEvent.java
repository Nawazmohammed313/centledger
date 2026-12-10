package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Transactional outbox row (ADR-0005, implemented Dec 2026 — see the addendum there; ADR-0009 for
 * the reliability picture).
 *
 * <p>Written in the <em>same Postgres transaction</em> as the business change it describes, by
 * {@link com.centledger.service.OutboxService}. The {@link com.centledger.service.OutboxRelay} then
 * publishes the row to Kafka and marks it published. That closes the dual-write window ADR-0005
 * used to document: a crash between the Postgres commit and the Kafka send can no longer lose an
 * event, because the row is already durable and the relay picks it up when the process returns.
 * Delivery stays at-least-once — a crash between the broker ack and marking the row published
 * causes a redelivery, which consumers deduplicate on {@code eventId}.
 *
 * <p>{@code partitionKey} is the Kafka record key (the tenant id), so all events for one tenant
 * land on the same partition (ordering per tenant, parallelism across tenants). {@code attempts}
 * and {@code lastError} are the relay's bookkeeping: a row that keeps failing stays unpublished and
 * visible to the outbox-lag alert and health indicator instead of being silently dropped. There is
 * no automatic dead-lettering of outbox rows — reordering a tenant's events by skipping a failed
 * one would be worse than waiting — see {@code docs/runbooks/dlq-replay.md}.
 *
 * <p>Row-level security is deliberately <em>not</em> enabled on this table: the relay reads across
 * tenants by design, and the table holds no card data — ids and amounts only, same as the Kafka
 * payloads.
 */
@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

  @Id private UUID id = UUID.randomUUID();

  @Column(name = "tenant_id", nullable = false)
  private UUID tenantId;

  @Column(nullable = false, length = 255)
  private String topic;

  @Column(name = "event_id", nullable = false, unique = true, length = 64)
  private String eventId;

  @Column(name = "partition_key", nullable = false, length = 64)
  private String partitionKey;

  @Column(name = "aggregate_id", nullable = false, length = 64)
  private String aggregateId;

  @Column(name = "event_type", nullable = false, length = 128)
  private String eventType;

  @Column(nullable = false, columnDefinition = "TEXT")
  private String payload;

  @Column(name = "correlation_id", length = 64)
  private String correlationId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  @Column(name = "published_at")
  private Instant publishedAt;

  @Column(nullable = false)
  private int attempts = 0;

  @Column(name = "last_error", columnDefinition = "TEXT")
  private String lastError;

  protected OutboxEvent() {}

  public OutboxEvent(
      UUID tenantId,
      String topic,
      String eventId,
      String partitionKey,
      String aggregateId,
      String eventType,
      String payload,
      String correlationId) {
    this.tenantId = tenantId;
    this.topic = topic;
    this.eventId = eventId;
    this.partitionKey = partitionKey;
    this.aggregateId = aggregateId;
    this.eventType = eventType;
    this.payload = payload;
    this.correlationId = correlationId;
  }

  public UUID getId() {
    return id;
  }

  public UUID getTenantId() {
    return tenantId;
  }

  public String getTopic() {
    return topic;
  }

  public String getEventId() {
    return eventId;
  }

  public String getPartitionKey() {
    return partitionKey;
  }

  public String getAggregateId() {
    return aggregateId;
  }

  public String getEventType() {
    return eventType;
  }

  public String getPayload() {
    return payload;
  }

  public String getCorrelationId() {
    return correlationId;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getPublishedAt() {
    return publishedAt;
  }

  public int getAttempts() {
    return attempts;
  }

  public String getLastError() {
    return lastError;
  }

  public void markPublished() {
    this.publishedAt = Instant.now();
  }

  public void recordFailedAttempt(String error) {
    this.attempts++;
    this.lastError = error == null ? null : error.substring(0, Math.min(error.length(), 2000));
  }
}
