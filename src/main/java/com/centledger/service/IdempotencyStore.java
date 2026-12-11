package com.centledger.service;

import com.centledger.model.IdempotencyKey;
import com.centledger.repository.IdempotencyKeyRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Database-backed idempotency store (ADR-0013).
 *
 * <p>The contract, in the shape of Stripe's {@code Idempotency-Key} behaviour (see {@code
 * docs/real-world-model.md}): the first execution records its response; a retry with the same
 * {@code (scope, key)} gets the saved response back and the work is never re-executed. The database
 * unique constraint on {@code (scope, key)} is the guard — two concurrent first executions race,
 * one wins the insert, the loser reads the winner's row. Redis ({@link IdempotencyService}) remains
 * a fast-path cache only; it is never the guarantee.
 *
 * <p>Records are retained by default. Callers that want expiry pass an {@code expiresAt}; webhook
 * records pass null (kept as the audit trail of what was answered to Stripe).
 */
@Service
public class IdempotencyStore {

  private final IdempotencyKeyRepository keys;

  public IdempotencyStore(IdempotencyKeyRepository keys) {
    this.keys = keys;
  }

  /** The saved record for this scope + key, if the request was already executed. */
  public Optional<IdempotencyKey> find(String scope, String key) {
    return keys.findByScopeAndKey(scope, key);
  }

  /** The saved response body for this scope + key, if one was recorded. */
  public Optional<String> savedResponseBody(String scope, String key) {
    return find(scope, key).map(IdempotencyKey::getResponseBody);
  }

  /**
   * Records the response of a first execution. A call for a scope + key that already has a row
   * returns the existing row without inserting: that is the replay path, and it is also what makes
   * a sequential retry safe. Two <em>concurrent</em> first executions can still both pass the
   * lookup and race on the insert; the database unique constraint on (scope, key) is the guard, and
   * the loser's insert fails with a constraint violation that rolls its transaction back — the
   * caller must not catch that and carry on in the same transaction (the Hibernate session is
   * unusable after a failed flush), it retries in a fresh transaction and the retry finds the
   * winner's row via the lookup above. For the webhook flow that retry is Stripe's own redelivery.
   */
  public IdempotencyKey record(
      String scope,
      String key,
      UUID tenantId,
      String requestHash,
      int responseStatus,
      String responseBody,
      Instant expiresAt) {
    return keys.findByScopeAndKey(scope, key)
        .orElseGet(
            () ->
                keys.saveAndFlush(
                    new IdempotencyKey(
                        scope,
                        key,
                        tenantId,
                        requestHash,
                        responseStatus,
                        responseBody,
                        expiresAt)));
  }

  /** Records a response that is retained indefinitely (webhook scope). */
  public IdempotencyKey recordRetained(
      String scope, String key, UUID tenantId, int responseStatus, String responseBody) {
    return record(scope, key, tenantId, null, responseStatus, responseBody, null);
  }
}
