package com.centledger.platform;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis cache for ledger account balances (ADR-0009, caching).
 *
 * <p>A balance is a {@code SUM} over the tenant's ledger entries for one account — an indexed
 * query, but one the dashboard and the drift report hit repeatedly. A 30-second TTL bounds the
 * staleness: a balance shown can lag reality by at most 30 s, and the cache is invalidated eagerly
 * on every posting ({@link com.centledger.web.LedgerController} calls {@link #invalidate(UUID,
 * UUID)} after a successful post), so in practice a write is visible on the very next read. The key
 * is scoped by tenant and account, so one tenant's balance can never be served to another — the
 * cache key carries the same tenancy as the query.
 *
 * <p>What is <em>not</em> cached: the hash-chain verification and the entry list itself.
 * Verification must always read the real rows, and the entry list is cursor-paginated from
 * Postgres. Redis is a cache, never a source of truth: any Redis failure falls back to computing
 * the balance from Postgres directly (fail open for a read cache) and is logged, so a dead Redis
 * degrades to an extra query, not an outage.
 */
@Component
public class LedgerBalanceCache {

  static final Duration TTL = Duration.ofSeconds(30);

  private static final Logger log = LoggerFactory.getLogger(LedgerBalanceCache.class);

  private final StringRedisTemplate redis;

  public LedgerBalanceCache(StringRedisTemplate redis) {
    this.redis = redis;
  }

  static String key(UUID tenantId, UUID accountId) {
    return "ledger:balance:" + tenantId + ":" + accountId;
  }

  public Optional<Long> get(UUID tenantId, UUID accountId) {
    try {
      String value = redis.opsForValue().get(key(tenantId, accountId));
      if (value == null) {
        return Optional.empty();
      }
      return Optional.of(Long.parseLong(value));
    } catch (Exception e) {
      log.warn("Ledger balance cache read failed, computing from Postgres", e);
      return Optional.empty();
    }
  }

  public void put(UUID tenantId, UUID accountId, long balanceCents) {
    try {
      redis.opsForValue().set(key(tenantId, accountId), Long.toString(balanceCents), TTL);
    } catch (Exception e) {
      log.warn("Ledger balance cache write failed, continuing without cache", e);
    }
  }

  public void invalidate(UUID tenantId, UUID accountId) {
    try {
      redis.delete(key(tenantId, accountId));
    } catch (Exception e) {
      log.warn("Ledger balance cache invalidate failed", e);
    }
  }
}
