package com.centledger.service;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Redis fast-path for idempotency keys. This is a cache, not the source of truth: Postgres unique
 * constraints (webhook_events PK, ledger idempotency_key, usage idempotency_key) are what guarantee
 * at-most-once processing if Redis is flushed or unavailable. If Redis is down, the caller must
 * proceed to the Postgres check, never fail the request.
 */
@Service
public class IdempotencyService {

  private static final Duration TTL = Duration.ofDays(7);

  private final StringRedisTemplate redis;

  public IdempotencyService(StringRedisTemplate redis) {
    this.redis = redis;
  }

  /** True if this key was already seen (and now recorded). */
  public boolean alreadySeen(String scope, String key) {
    try {
      Boolean absent = redis.opsForValue().setIfAbsent("idem:" + scope + ":" + key, "1", TTL);
      return Boolean.FALSE.equals(absent);
    } catch (Exception e) {
      return false; // Redis unavailable: fall through to the Postgres check.
    }
  }
}
