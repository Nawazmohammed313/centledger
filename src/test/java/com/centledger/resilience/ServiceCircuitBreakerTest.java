package com.centledger.resilience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.resilience.ServiceCircuitBreaker.State;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/**
 * Circuit breaker state machine, tested without sleeping: time is a mutable clock. Written in a VM
 * without Java/Maven — run {@code mvn test} before claiming a green build.
 */
class ServiceCircuitBreakerTest {

  /** A clock the test can move forward by hand. */
  static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration d) {
      now = now.plus(d);
    }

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
  }

  private static ServiceCircuitBreaker breaker(MutableClock clock) {
    return new ServiceCircuitBreaker(3, Duration.ofSeconds(30), clock);
  }

  @Test
  void closedAllowsRequestsAndSuccessResetsFailures() {
    MutableClock clock = new MutableClock(Instant.parse("2026-12-10T00:00:00Z"));
    ServiceCircuitBreaker b = breaker(clock);
    assertEquals(State.CLOSED, b.getState());
    assertTrue(b.allowRequest());
    b.recordFailure();
    b.recordFailure();
    b.recordSuccess();
    assertEquals(State.CLOSED, b.getState());
    // Three failures are now needed again — the success reset the count.
    b.recordFailure();
    b.recordFailure();
    assertEquals(State.CLOSED, b.getState());
  }

  @Test
  void opensAfterThresholdAndFailsFast() {
    MutableClock clock = new MutableClock(Instant.parse("2026-12-10T00:00:00Z"));
    ServiceCircuitBreaker b = breaker(clock);
    b.recordFailure();
    b.recordFailure();
    b.recordFailure();
    assertEquals(State.OPEN, b.getState());
    assertFalse(b.allowRequest());
    assertFalse(b.allowRequest());
  }

  @Test
  void halfOpenProbeSuccessClosesAgain() {
    MutableClock clock = new MutableClock(Instant.parse("2026-12-10T00:00:00Z"));
    ServiceCircuitBreaker b = breaker(clock);
    b.recordFailure();
    b.recordFailure();
    b.recordFailure();
    assertEquals(State.OPEN, b.getState());
    clock.advance(Duration.ofSeconds(31));
    assertTrue(b.allowRequest()); // the single probe
    assertFalse(b.allowRequest()); // second caller fails fast, not a probe
    b.recordSuccess();
    assertEquals(State.CLOSED, b.getState());
    assertTrue(b.allowRequest());
  }

  @Test
  void halfOpenProbeFailureReopens() {
    MutableClock clock = new MutableClock(Instant.parse("2026-12-10T00:00:00Z"));
    ServiceCircuitBreaker b = breaker(clock);
    b.recordFailure();
    b.recordFailure();
    b.recordFailure();
    clock.advance(Duration.ofSeconds(31));
    assertTrue(b.allowRequest());
    b.recordFailure();
    assertEquals(State.OPEN, b.getState());
    assertFalse(b.allowRequest());
  }

  @Test
  void openWindowNotYetExpiredStaysOpen() {
    MutableClock clock = new MutableClock(Instant.parse("2026-12-10T00:00:00Z"));
    ServiceCircuitBreaker b = breaker(clock);
    b.recordFailure();
    b.recordFailure();
    b.recordFailure();
    clock.advance(Duration.ofSeconds(29));
    assertEquals(State.OPEN, b.getState());
    assertFalse(b.allowRequest());
  }

  @Test
  void invalidConfigurationRejected() {
    assertThrows(
        IllegalArgumentException.class, () -> new ServiceCircuitBreaker(0, Duration.ofSeconds(30)));
    assertThrows(IllegalArgumentException.class, () -> new ServiceCircuitBreaker(3, Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> new ServiceCircuitBreaker(3, Duration.ofSeconds(30), null));
  }
}
