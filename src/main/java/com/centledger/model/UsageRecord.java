package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** One metered-usage event, e.g. "api_calls: 120". Aggregated for billing. */
@Entity
@Table(name = "usage_records")
public class UsageRecord {

  @Id private UUID id = UUID.randomUUID();

  @Column(name = "tenant_id", nullable = false)
  private UUID tenantId;

  @Column(name = "subscription_id", nullable = false)
  private UUID subscriptionId;

  @Column(name = "metric", nullable = false)
  private String metric;

  @Column(nullable = false)
  private long quantity;

  /** Client-supplied idempotency key: replays of the same event are ignored. */
  @Column(name = "idempotency_key", nullable = false)
  private String idempotencyKey;

  @Column(name = "recorded_at", nullable = false)
  private Instant recordedAt = Instant.now();

  protected UsageRecord() {}

  public UsageRecord(
      UUID tenantId, UUID subscriptionId, String metric, long quantity, String idempotencyKey) {
    if (quantity < 0) throw new IllegalArgumentException("quantity must be >= 0");
    this.tenantId = tenantId;
    this.subscriptionId = subscriptionId;
    this.metric = metric;
    this.quantity = quantity;
    this.idempotencyKey = idempotencyKey;
  }

  public UUID getId() {
    return id;
  }

  public UUID getTenantId() {
    return tenantId;
  }

  public UUID getSubscriptionId() {
    return subscriptionId;
  }

  public String getMetric() {
    return metric;
  }

  public long getQuantity() {
    return quantity;
  }

  public String getIdempotencyKey() {
    return idempotencyKey;
  }

  public Instant getRecordedAt() {
    return recordedAt;
  }
}
