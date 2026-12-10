package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** One step in the failed-payment (dunning) sequence for a subscription. */
@Entity
@Table(name = "dunning_attempts")
public class DunningAttempt {

  public enum Outcome {
    RETRY_SCHEDULED,
    RETRIED,
    RECOVERED,
    EXHAUSTED,
    CANCELED
  }

  @Id private UUID id = UUID.randomUUID();

  @Column(name = "tenant_id", nullable = false)
  private UUID tenantId;

  @Column(name = "subscription_id", nullable = false)
  private UUID subscriptionId;

  @Column(name = "invoice_id")
  private UUID invoiceId;

  @Column(name = "attempt_number", nullable = false)
  private int attemptNumber;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Outcome outcome;

  @Column(name = "next_retry_at")
  private Instant nextRetryAt;

  @Column(name = "failure_reason")
  private String failureReason;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  protected DunningAttempt() {}

  public DunningAttempt(
      UUID tenantId,
      UUID subscriptionId,
      UUID invoiceId,
      int attemptNumber,
      Outcome outcome,
      Instant nextRetryAt,
      String failureReason) {
    this.tenantId = tenantId;
    this.subscriptionId = subscriptionId;
    this.invoiceId = invoiceId;
    this.attemptNumber = attemptNumber;
    this.outcome = outcome;
    this.nextRetryAt = nextRetryAt;
    this.failureReason = failureReason;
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

  public int getAttemptNumber() {
    return attemptNumber;
  }

  public Outcome getOutcome() {
    return outcome;
  }

  public Instant getNextRetryAt() {
    return nextRetryAt;
  }

  public String getFailureReason() {
    return failureReason;
  }
}
