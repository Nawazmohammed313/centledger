package com.centledger.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;

/**
 * A durable idempotency record (ADR-0013).
 *
 * <p>One row per logical request, keyed by {@code (scope, key)} with a database unique constraint —
 * the constraint, not Redis and not application memory, is what makes a retry safe. The row stores
 * the response that was returned the first time ({@code responseStatus} + {@code responseBody}), so
 * a duplicate delivery replays the saved response instead of re-executing the work. Rows are
 * retained: {@code expiresAt} is null for webhook records, which are kept indefinitely as the audit
 * trail of what Stripe was told; a scope that wants expiry (for example a client {@code
 * Idempotency-Key} on a POST) sets it and a cleanup job may delete expired rows.
 *
 * <p>Scopes in use: {@code stripe-webhook} (key = the Stripe event id, response = the JSON outcome
 * body returned to Stripe). The tenant is recorded when known; for a webhook it is null at claim
 * time, because the tenant is only known after the payload is inspected — the key, not the tenant,
 * is the identity. Row-level security is deliberately <em>not</em> enabled on this table: the
 * webhook handler looks a key up before any tenant is established, exactly like {@code
 * webhook_events}.
 */
@Entity
@Table(
    name = "idempotency_keys",
    uniqueConstraints = @UniqueConstraint(columnNames = {"scope", "idempotency_key"}))
public class IdempotencyKey {

  @Id private UUID id = UUID.randomUUID();

  @Column(nullable = false, length = 64)
  private String scope;

  // Column is idempotency_key, not key: KEY is a reserved word in
  // PostgreSQL (and H2), so an unquoted `key` column breaks DDL.
  @Column(name = "idempotency_key", nullable = false, length = 255)
  private String key;

  @Column(name = "tenant_id")
  private UUID tenantId;

  @Column(name = "request_hash", length = 128)
  private String requestHash;

  @Column(name = "response_status", nullable = false)
  private int responseStatus;

  @Column(name = "response_body", nullable = false, columnDefinition = "TEXT")
  private String responseBody;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  @Column(name = "expires_at")
  private Instant expiresAt;

  protected IdempotencyKey() {}

  public IdempotencyKey(
      String scope,
      String key,
      UUID tenantId,
      String requestHash,
      int responseStatus,
      String responseBody,
      Instant expiresAt) {
    this.scope = scope;
    this.key = key;
    this.tenantId = tenantId;
    this.requestHash = requestHash;
    this.responseStatus = responseStatus;
    this.responseBody = responseBody;
    this.expiresAt = expiresAt;
  }

  public UUID getId() {
    return id;
  }

  public String getScope() {
    return scope;
  }

  public String getKey() {
    return key;
  }

  public UUID getTenantId() {
    return tenantId;
  }

  public String getRequestHash() {
    return requestHash;
  }

  public int getResponseStatus() {
    return responseStatus;
  }

  public String getResponseBody() {
    return responseBody;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }
}
