package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** A SaaS customer organisation. Every other tenant-scoped row points here. */
@Entity
@Table(name = "tenants")
public class Tenant {

  @Id private UUID id = UUID.randomUUID();

  @Column(nullable = false, unique = true)
  private String slug;

  @Column(nullable = false)
  private String name;

  @Column(name = "stripe_customer_id")
  private String stripeCustomerId;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  protected Tenant() {}

  public Tenant(String slug, String name) {
    this.slug = slug;
    this.name = name;
  }

  public UUID getId() {
    return id;
  }

  public String getSlug() {
    return slug;
  }

  public String getName() {
    return name;
  }

  public String getStripeCustomerId() {
    return stripeCustomerId;
  }

  public void setStripeCustomerId(String stripeCustomerId) {
    this.stripeCustomerId = stripeCustomerId;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}
