package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** A billing invoice issued to a tenant's customer. Amounts in cents. */
@Entity
@Table(name = "invoices")
public class Invoice {

  public enum Status {
    DRAFT,
    OPEN,
    PAID,
    VOID,
    UNCOLLECTIBLE
  }

  @Id private UUID id = UUID.randomUUID();

  @Column(name = "tenant_id", nullable = false)
  private UUID tenantId;

  @Column(name = "subscription_id")
  private UUID subscriptionId;

  @Column(nullable = false)
  private String number;

  @Column(name = "amount_cents", nullable = false)
  private long amountCents;

  @Column(name = "amount_paid_cents", nullable = false)
  private long amountPaidCents;

  @Column(nullable = false)
  private String currency = "USD";

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Status status = Status.DRAFT;

  @Column(name = "stripe_invoice_id", unique = true)
  private String stripeInvoiceId;

  @Column(name = "due_at")
  private Instant dueAt;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  protected Invoice() {}

  public Invoice(UUID tenantId, UUID subscriptionId, String number, long amountCents) {
    this.tenantId = tenantId;
    this.subscriptionId = subscriptionId;
    this.number = number;
    this.amountCents = amountCents;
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

  public String getNumber() {
    return number;
  }

  public long getAmountCents() {
    return amountCents;
  }

  public long getAmountPaidCents() {
    return amountPaidCents;
  }

  public void setAmountPaidCents(long v) {
    this.amountPaidCents = v;
  }

  public String getCurrency() {
    return currency;
  }

  public Status getStatus() {
    return status;
  }

  public void setStatus(Status s) {
    this.status = s;
  }

  public String getStripeInvoiceId() {
    return stripeInvoiceId;
  }

  public void setStripeInvoiceId(String s) {
    this.stripeInvoiceId = s;
  }

  public Instant getDueAt() {
    return dueAt;
  }

  public void setDueAt(Instant v) {
    this.dueAt = v;
  }

  public long getAmountDueCents() {
    return amountCents - amountPaidCents;
  }
}
