package com.centledger.repository;

import com.centledger.model.IdempotencyKey;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Durable idempotency records (ADR-0013). The unique constraint on (scope, key) is the guard; the
 * row also carries the saved response for replay.
 */
public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {
  Optional<IdempotencyKey> findByScopeAndKey(String scope, String key);
}
