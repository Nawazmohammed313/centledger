package com.centledger.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.centledger.security.RefreshTokenStore.RefreshException;
import com.centledger.security.RefreshTokenStore.RefreshException.Reason;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Refresh-token store: single-use rotation, replay = whole family revoked (theft signal), expiry,
 * logout-all, session listing.
 */
class RefreshTokenStoreTest {

  /** Mutable clock so expiry and rotation can be tested without sleeping. */
  private static final class MutableClock extends Clock {
    private Instant now = Instant.parse("2026-12-10T00:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneId.of("UTC");
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }

    void advance(Duration d) {
      now = now.plus(d);
    }
  }

  private static final Duration TTL = Duration.ofDays(7);

  private String issue(RefreshTokenStore store) {
    return store.create(
        "demo-owner",
        "11111111-1111-1111-1111-111111111111",
        List.of("OWNER"),
        List.of(),
        "device",
        "127.0.0.1",
        TTL);
  }

  @Test
  void rotationIssuesNewTokenAndOldOneIsDead() {
    RefreshTokenStore store = new RefreshTokenStore(new MutableClock());
    String first = issue(store);
    RefreshTokenStore.Rotation rotated = store.rotate(first, TTL);
    assertThat(rotated.newRefreshToken()).isNotNull();
    assertThat(rotated.newRefreshToken()).isNotEqualTo(first);
    // The old token is single-use: rotating it again is reuse.
    assertThatThrownBy(() -> store.rotate(first, TTL))
        .isInstanceOf(RefreshException.class)
        .extracting(e -> ((RefreshException) e).reason())
        .isEqualTo(Reason.REUSED);
  }

  @Test
  void replayRevokesTheWholeFamily() {
    RefreshTokenStore store = new RefreshTokenStore(new MutableClock());
    String first = issue(store);
    RefreshTokenStore.Rotation rotated = store.rotate(first, TTL);
    // Attacker replays the already-rotated token: reuse detected.
    assertThatThrownBy(() -> store.rotate(first, TTL))
        .isInstanceOf(RefreshException.class)
        .extracting(e -> ((RefreshException) e).reason())
        .isEqualTo(Reason.REUSED);
    // The legitimate new token is dead too — the family is revoked.
    assertThatThrownBy(() -> store.rotate(rotated.newRefreshToken(), TTL))
        .isInstanceOf(RefreshException.class)
        .extracting(e -> ((RefreshException) e).reason())
        .isEqualTo(Reason.REVOKED);
    assertThat(store.sessionsFor("demo-owner")).isEmpty();
  }

  @Test
  void expiredTokenIsRejectedAndLogoutAllRevokesEverything() {
    MutableClock clock = new MutableClock();
    RefreshTokenStore store = new RefreshTokenStore(clock);
    String issued = issue(store);
    clock.advance(Duration.ofDays(8));
    assertThatThrownBy(() -> store.rotate(issued, TTL))
        .isInstanceOf(RefreshException.class)
        .extracting(e -> ((RefreshException) e).reason())
        .isEqualTo(Reason.EXPIRED);

    String fresh = issue(store);
    assertThat(store.sessionsFor("demo-owner")).hasSize(1);
    store.revokeAllForUser("demo-owner");
    assertThatThrownBy(() -> store.rotate(fresh, TTL))
        .isInstanceOf(RefreshException.class)
        .extracting(e -> ((RefreshException) e).reason())
        .isEqualTo(Reason.REVOKED);
    assertThat(store.sessionsFor("demo-owner")).isEmpty();
  }

  @Test
  void unknownTokenIsRejected() {
    RefreshTokenStore store = new RefreshTokenStore(Clock.systemUTC());
    assertThatThrownBy(() -> store.rotate("not-a-real-token", TTL))
        .isInstanceOf(RefreshException.class)
        .extracting(e -> ((RefreshException) e).reason())
        .isEqualTo(Reason.UNKNOWN);
  }
}
