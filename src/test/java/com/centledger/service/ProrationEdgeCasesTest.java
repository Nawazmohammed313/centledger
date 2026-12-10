package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Proration edges: period-start change, leap February, a DST-spanning period (seconds, not
 * wall-clock days), cancellation credit, and the trial boundary.
 */
class ProrationEdgeCasesTest {

  private final ProrationService proration = new ProrationService();

  @Test
  void changeAtPeriodStartChargesFullDifference() {
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    Instant end = Instant.parse("2026-01-31T00:00:00Z");
    ProrationService.Proration result =
        proration.prorate(Money.usd(3000), Money.usd(6000), start, end, start);
    assertEquals(3000, result.creditForUnusedOldPlan().cents());
    assertEquals(6000, result.chargeForNewPlan().cents());
    assertEquals(3000, result.netDue().cents());
  }

  @Test
  void changeAtPeriodEndIsRejected() {
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    Instant end = Instant.parse("2026-01-31T00:00:00Z");
    assertThrows(
        IllegalArgumentException.class,
        () -> proration.prorate(Money.usd(3000), Money.usd(6000), start, end, end));
  }

  @Test
  void leapFebruary2028Uses29Days() {
    // Feb 2028: 29 days; change Feb 15 leaves 15 days.
    Instant start = Instant.parse("2028-02-01T00:00:00Z");
    Instant end = Instant.parse("2028-03-01T00:00:00Z");
    Instant change = Instant.parse("2028-02-15T00:00:00Z");
    ProrationService.Proration result =
        proration.prorate(Money.usd(3000), Money.usd(6000), start, end, change);
    assertEquals(1552, result.creditForUnusedOldPlan().cents());
    assertEquals(3103, result.chargeForNewPlan().cents());
    assertEquals(1551, result.netDue().cents());
  }

  @Test
  void dstSpanningPeriodUsesElapsedSecondsNotWallClockDays() {
    // Period Mar 1 -> Apr 1 2026 in America/New_York: 31 wall-clock days
    // but only 2,674,800 seconds (spring forward loses an hour on Mar 8).
    // Change Mar 16 00:00 local leaves 1,382,400 seconds.
    // Credit 1550 / charge 3101 / net 1551 — a naive 31-day/16-day
    // calculation would give 1548, undercharging by 3 cents.
    Instant start = Instant.parse("2026-03-01T05:00:00Z"); // Mar 1 00:00 EST
    Instant end = Instant.parse("2026-04-01T04:00:00Z"); // Apr 1 00:00 EDT
    Instant change = Instant.parse("2026-03-16T04:00:00Z"); // Mar 16 00:00 EDT
    ProrationService.Proration result =
        proration.prorate(Money.usd(3000), Money.usd(6000), start, end, change);
    assertEquals(1550, result.creditForUnusedOldPlan().cents());
    assertEquals(3101, result.chargeForNewPlan().cents());
    assertEquals(1551, result.netDue().cents());
  }

  @Test
  void negativePriceIsRejected() {
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    Instant end = Instant.parse("2026-01-31T00:00:00Z");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            proration.prorate(
                Money.usd(-3000),
                Money.usd(6000),
                start,
                end,
                Instant.parse("2026-01-16T00:00:00Z")));
  }

  @Test
  void cancelCreditMidPeriodRefundsUnusedRemainder() {
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    Instant end = Instant.parse("2026-02-01T00:00:00Z");
    // Jan 16 leaves 16 of 31 days: 3100 * 16/31 = 1600.
    assertEquals(
        1600,
        proration
            .cancelCredit(Money.usd(3100), start, end, Instant.parse("2026-01-16T00:00:00Z"))
            .cents());
    assertEquals(3100, proration.cancelCredit(Money.usd(3100), start, end, start).cents());
  }

  @Test
  void cancelCreditAtPeriodEndIsRejected() {
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    Instant end = Instant.parse("2026-02-01T00:00:00Z");
    assertThrows(
        IllegalArgumentException.class,
        () -> proration.cancelCredit(Money.usd(3100), start, end, end));
  }

  @Test
  void trialEndsExactlyAtTrialEndInstant() {
    Instant trialEnds = Instant.parse("2026-01-15T00:00:00Z");
    assertTrue(proration.isInTrial(Instant.parse("2026-01-14T23:59:59Z"), trialEnds));
    assertFalse(proration.isInTrial(trialEnds, trialEnds));
    assertFalse(proration.isInTrial(Instant.parse("2026-01-15T00:00:01Z"), trialEnds));
  }
}
