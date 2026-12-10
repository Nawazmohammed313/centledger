package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/**
 * A billing plan. Prices are integer cents per billing period; a plan is shared across tenants (it
 * is catalogue data, not tenant data) and is versioned by creating a new row rather than editing a
 * live price.
 */
@Entity
@Table(name = "plans")
public class Plan {

  @Id private UUID id = UUID.randomUUID();

  @Column(nullable = false, unique = true)
  private String code;

  @Column(nullable = false)
  private String name;

  /** Price in minor units (cents) per period. */
  @Column(name = "price_cents", nullable = false)
  private long priceCents;

  @Column(nullable = false)
  private String currency = "USD";

  /** "MONTH" or "YEAR". */
  @Column(name = "billing_interval", nullable = false)
  private String billingInterval = "MONTH";

  @Column(name = "trial_days", nullable = false)
  private int trialDays;

  /** Stripe Price id in test mode, e.g. price_test_... May be null until linked. */
  @Column(name = "stripe_price_id")
  private String stripePriceId;

  protected Plan() {}

  public Plan(String code, String name, long priceCents, String billingInterval, int trialDays) {
    this.code = code;
    this.name = name;
    this.priceCents = priceCents;
    this.billingInterval = billingInterval;
    this.trialDays = trialDays;
  }

  public UUID getId() {
    return id;
  }

  public String getCode() {
    return code;
  }

  public String getName() {
    return name;
  }

  public long getPriceCents() {
    return priceCents;
  }

  public String getCurrency() {
    return currency;
  }

  public String getBillingInterval() {
    return billingInterval;
  }

  public int getTrialDays() {
    return trialDays;
  }

  public String getStripePriceId() {
    return stripePriceId;
  }

  public void setStripePriceId(String stripePriceId) {
    this.stripePriceId = stripePriceId;
  }
}
