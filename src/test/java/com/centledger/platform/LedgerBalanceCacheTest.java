package com.centledger.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * Ledger balance cache (ADR-0009): tenant-scoped keys, string round-trip of the balance in cents,
 * Redis-down fail-open on read and write. Written in a VM without Java/Maven — run {@code mvn test}
 * before claiming a green build.
 */
@ExtendWith(MockitoExtension.class)
class LedgerBalanceCacheTest {

  private static final UUID TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ACCOUNT = UUID.fromString("22222222-2222-2222-2222-222222222222");

  @Mock StringRedisTemplate redis;

  @Mock ValueOperations<String, String> ops;

  private LedgerBalanceCache cache() {
    when(redis.opsForValue()).thenReturn(ops);
    return new LedgerBalanceCache(redis);
  }

  @Test
  void keyIsScopedByTenantAndAccount() {
    assertEquals(
        "ledger:balance:" + TENANT + ":" + ACCOUNT, LedgerBalanceCache.key(TENANT, ACCOUNT));
  }

  @Test
  void missReturnsEmpty() {
    when(ops.get(anyString())).thenReturn(null);
    assertTrue(cache().get(TENANT, ACCOUNT).isEmpty());
  }

  @Test
  void putThenGetRoundTripsTheBalance() {
    when(ops.get(anyString())).thenReturn("4999");
    LedgerBalanceCache c = cache();
    c.put(TENANT, ACCOUNT, 4999L);

    Optional<Long> got = c.get(TENANT, ACCOUNT);
    assertTrue(got.isPresent());
    assertEquals(4999L, got.get());
    verify(ops)
        .set(eq(LedgerBalanceCache.key(TENANT, ACCOUNT)), eq("4999"), eq(LedgerBalanceCache.TTL));
  }

  @Test
  void redisDownOnReadFailsOpenToEmpty() {
    when(ops.get(anyString())).thenThrow(new RuntimeException("redis down"));
    assertTrue(cache().get(TENANT, ACCOUNT).isEmpty(), "a cache failure must not fail the read");
  }

  @Test
  void redisDownOnWriteDoesNotThrow() {
    org.mockito.Mockito.doThrow(new RuntimeException("redis down"))
        .when(ops)
        .set(anyString(), anyString(), any(Duration.class));
    cache().put(TENANT, ACCOUNT, 100L); // must not throw
  }

  @Test
  void malformedCachedValueIsTreatedAsMiss() {
    when(ops.get(anyString())).thenReturn("not-a-number");
    assertTrue(cache().get(TENANT, ACCOUNT).isEmpty());
  }

  @Test
  void invalidateDeletesTheTenantScopedKey() {
    // No opsForValue() stub here: invalidate() only calls redis.delete(...),
    // and a stubbed-but-unused opsForValue() fails Mockito's strict stubs.
    new LedgerBalanceCache(redis).invalidate(TENANT, ACCOUNT);
    verify(redis).delete(LedgerBalanceCache.key(TENANT, ACCOUNT));
  }
}
