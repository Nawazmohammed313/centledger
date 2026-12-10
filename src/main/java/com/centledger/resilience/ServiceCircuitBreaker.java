package com.centledger.resilience;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * A small, dependency-free circuit breaker for calls to another service.
 *
 * <p>States: CLOSED (calls pass; consecutive failures are counted) → OPEN (calls fail fast without
 * touching the network) → HALF_OPEN (one probe call is allowed) → CLOSED on probe success, back to
 * OPEN on probe failure. Deliberately not Resilience4j: the project has no resilience library on
 * the classpath, and a ~100-line breaker with no new dependency is easier to review, test, and
 * reason about than a framework whose defaults nobody reads. (Same design as the sibling project
 * ledgerflow's breaker, copied per-repo — each portfolio project is standalone and takes no
 * cross-repo dependency.)
 *
 * <p>Thread-safe: all state transitions are synchronized. The breaker records one outcome per
 * logical call (not per retry attempt) — the client decides what counts as a failure; the breaker
 * only counts.
 *
 * <p>A {@link Clock} is injected so tests can move time without sleeping: production passes {@code
 * Clock.systemUTC()}.
 */
public class ServiceCircuitBreaker {

  public enum State {
    CLOSED,
    OPEN,
    HALF_OPEN
  }

  private final int failureThreshold;
  private final Duration openDuration;
  private final Clock clock;

  private State state = State.CLOSED;
  private int consecutiveFailures;
  private Instant openedAt;
  private boolean probeInFlight;

  public ServiceCircuitBreaker(int failureThreshold, Duration openDuration) {
    this(failureThreshold, openDuration, Clock.systemUTC());
  }

  public ServiceCircuitBreaker(int failureThreshold, Duration openDuration, Clock clock) {
    if (failureThreshold < 1) {
      throw new IllegalArgumentException("failureThreshold must be >= 1");
    }
    if (openDuration == null || openDuration.isNegative() || openDuration.isZero()) {
      throw new IllegalArgumentException("openDuration must be positive");
    }
    if (clock == null) {
      throw new IllegalArgumentException("clock must not be null");
    }
    this.failureThreshold = failureThreshold;
    this.openDuration = openDuration;
    this.clock = clock;
  }

  /**
   * @return true if the caller may attempt the downstream call. When this returns true in
   *     HALF_OPEN, the caller owns the single probe: it must call {@link #recordSuccess()} or
   *     {@link #recordFailure()} exactly once for that attempt.
   */
  public synchronized boolean allowRequest() {
    switch (state) {
      case CLOSED:
        return true;
      case OPEN:
        if (!clock.instant().isBefore(openedAt.plus(openDuration))) {
          state = State.HALF_OPEN;
          probeInFlight = true;
          return true;
        }
        return false;
      case HALF_OPEN:
        // One probe at a time: a second caller fails fast rather
        // than hammering a recovering service.
        if (probeInFlight) {
          return false;
        }
        probeInFlight = true;
        return true;
      default:
        return false;
    }
  }

  public synchronized void recordSuccess() {
    consecutiveFailures = 0;
    probeInFlight = false;
    state = State.CLOSED;
  }

  public synchronized void recordFailure() {
    probeInFlight = false;
    if (state == State.HALF_OPEN) {
      trip();
      return;
    }
    consecutiveFailures++;
    if (consecutiveFailures >= failureThreshold) {
      trip();
    }
  }

  private void trip() {
    state = State.OPEN;
    openedAt = clock.instant();
    consecutiveFailures = 0;
  }

  public synchronized State getState() {
    // An expired OPEN window is only promoted to HALF_OPEN by the
    // next allowRequest() call; report it as HALF_OPEN once expired
    // so health/metrics do not claim the breaker is open forever.
    if (state == State.OPEN
        && openedAt != null
        && !clock.instant().isBefore(openedAt.plus(openDuration))) {
      return State.HALF_OPEN;
    }
    return state;
  }
}
