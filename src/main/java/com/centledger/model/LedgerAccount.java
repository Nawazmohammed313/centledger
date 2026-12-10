package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * A ledger account (e.g. CASH, ACCOUNTS_RECEIVABLE, REVENUE, REFUNDS). Accounts are tenant-scoped;
 * the chart of accounts is seeded per tenant.
 */
@Entity
@Table(name = "ledger_accounts")
public class LedgerAccount {

  public enum Type {
    ASSET,
    LIABILITY,
    REVENUE,
    EXPENSE,
    EQUITY
  }

  @Id private UUID id = UUID.randomUUID();

  @Column(name = "tenant_id", nullable = false)
  private UUID tenantId;

  @Column(nullable = false)
  private String code;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private String type;

  @Column(nullable = false)
  private String currency = "USD";

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  protected LedgerAccount() {}

  public LedgerAccount(UUID tenantId, String code, String name, Type type) {
    this.tenantId = tenantId;
    this.code = code;
    this.name = name;
    this.type = type.name();
  }

  public UUID getId() {
    return id;
  }

  public UUID getTenantId() {
    return tenantId;
  }

  public String getCode() {
    return code;
  }

  public String getName() {
    return name;
  }

  public String getType() {
    return type;
  }

  public String getCurrency() {
    return currency;
  }
}
