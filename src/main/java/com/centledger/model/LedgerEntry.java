package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * One side of one double-entry posting. Append-only: there is no update or delete path for this
 * entity anywhere in the codebase. A correction is a new reversing entry that references the
 * original.
 *
 * <p>Invariant (enforced in LedgerService, checked in tests): for any posting_id, sum(debit_cents)
 * == sum(credit_cents).
 */
@Entity
@Table(name = "ledger_entries")
public class LedgerEntry {

  @Id private UUID id = UUID.randomUUID();

  @Column(name = "tenant_id", nullable = false)
  private UUID tenantId;

  /** Groups the debit and credit legs of one posting. */
  @Column(name = "posting_id", nullable = false)
  private UUID postingId;

  @Column(name = "account_id", nullable = false)
  private UUID accountId;

  @Column(name = "debit_cents", nullable = false)
  private long debitCents;

  @Column(name = "credit_cents", nullable = false)
  private long creditCents;

  @Column(nullable = false)
  private String currency = "USD";

  @Column(nullable = false)
  private String memo = "";

  /** Hash-chain link: SHA-256(previous_hash || canonical entry bytes). */
  @Column(name = "previous_hash", nullable = false)
  private String previousHash;

  @Column(name = "entry_hash", nullable = false, unique = true)
  private String entryHash;

  /** External idempotency key, e.g. a Stripe event id. Unique per tenant. */
  @Column(name = "idempotency_key")
  private String idempotencyKey;

  @Column(name = "posted_at", nullable = false)
  private Instant postedAt = Instant.now();

  protected LedgerEntry() {}

  /**
   * Full constructor: the caller supplies id/postedAt so the hash can be computed from the exact
   * values stored (see LedgerService.post).
   */
  public LedgerEntry(
      UUID id,
      Instant postedAt,
      UUID tenantId,
      UUID postingId,
      UUID accountId,
      long debitCents,
      long creditCents,
      String memo,
      String previousHash,
      String entryHash,
      String idempotencyKey) {
    this(
        tenantId,
        postingId,
        accountId,
        debitCents,
        creditCents,
        memo,
        previousHash,
        entryHash,
        idempotencyKey);
    this.id = id;
    this.postedAt = postedAt;
  }

  public LedgerEntry(
      UUID tenantId,
      UUID postingId,
      UUID accountId,
      long debitCents,
      long creditCents,
      String memo,
      String previousHash,
      String entryHash,
      String idempotencyKey) {
    if (debitCents < 0 || creditCents < 0) {
      throw new IllegalArgumentException("legs must be non-negative; use the other side");
    }
    if (debitCents != 0 && creditCents != 0) {
      throw new IllegalArgumentException("one leg per entry: debit xor credit");
    }
    this.tenantId = tenantId;
    this.postingId = postingId;
    this.accountId = accountId;
    this.debitCents = debitCents;
    this.creditCents = creditCents;
    this.memo = memo == null ? "" : memo;
    this.previousHash = previousHash;
    this.entryHash = entryHash;
    this.idempotencyKey = idempotencyKey;
  }

  public UUID getId() {
    return id;
  }

  public UUID getTenantId() {
    return tenantId;
  }

  public UUID getPostingId() {
    return postingId;
  }

  public UUID getAccountId() {
    return accountId;
  }

  public long getDebitCents() {
    return debitCents;
  }

  public long getCreditCents() {
    return creditCents;
  }

  public String getCurrency() {
    return currency;
  }

  /**
   * Set at posting time only (LedgerService.post, before the row is saved): the currency is part of
   * the hashed canonical bytes, so it must be fixed before the hash is computed, never changed
   * after.
   */
  public void setCurrency(String currency) {
    if (currency == null || !currency.matches("[A-Z]{3}")) {
      throw new IllegalArgumentException("currency must be a 3-letter ISO code");
    }
    this.currency = currency;
  }

  public String getMemo() {
    return memo;
  }

  public String getPreviousHash() {
    return previousHash;
  }

  public String getEntryHash() {
    return entryHash;
  }

  public String getIdempotencyKey() {
    return idempotencyKey;
  }

  public Instant getPostedAt() {
    return postedAt;
  }
}
