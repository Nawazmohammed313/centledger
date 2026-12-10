package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Record of one Stripe webhook delivery. The Stripe event id is the primary key: a second delivery
 * of the same event collides here and is acknowledged without re-processing. That single fact is
 * what makes webhook handling idempotent (see StripeWebhookService and ADR-0003).
 */
@Entity
@Table(name = "webhook_events")
public class WebhookEvent {

  public enum ProcessingStatus {
    RECEIVED,
    PROCESSED,
    DUPLICATE_SKIPPED,
    FAILED
  }

  /** Stripe event id, e.g. evt_test_... — the idempotency key. */
  @Id private String id;

  @Column(name = "tenant_id")
  private UUID tenantId;

  @Column(name = "event_type", nullable = false)
  private String eventType;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private ProcessingStatus status = ProcessingStatus.RECEIVED;

  @Column(name = "stripe_created")
  private Long stripeCreated;

  @Column(name = "error_message")
  private String errorMessage;

  @Column(name = "received_at", nullable = false)
  private Instant receivedAt = Instant.now();

  @Column(name = "processed_at")
  private Instant processedAt;

  protected WebhookEvent() {}

  public WebhookEvent(String id, String eventType, Long stripeCreated) {
    this.id = id;
    this.eventType = eventType;
    this.stripeCreated = stripeCreated;
  }

  public String getId() {
    return id;
  }

  public UUID getTenantId() {
    return tenantId;
  }

  public void setTenantId(UUID v) {
    this.tenantId = v;
  }

  public String getEventType() {
    return eventType;
  }

  public ProcessingStatus getStatus() {
    return status;
  }

  public void setStatus(ProcessingStatus s) {
    this.status = s;
  }

  public Long getStripeCreated() {
    return stripeCreated;
  }

  public String getErrorMessage() {
    return errorMessage;
  }

  public void setErrorMessage(String v) {
    this.errorMessage = v;
  }

  public Instant getReceivedAt() {
    return receivedAt;
  }

  public Instant getProcessedAt() {
    return processedAt;
  }

  public void markProcessed() {
    this.status = ProcessingStatus.PROCESSED;
    this.processedAt = Instant.now();
  }
}
