package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Proration: half the period left on a $30 plan, moving to $60. Expected: $15 credit, $30 charge,
 * $15 net due. Integer cents only.
 */
class ProrationServiceTest {

  private final ProrationService proration = new ProrationService();

  @Test
  void halfPeriodUpgrade() {
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    Instant end = Instant.parse("2026-01-31T00:00:00Z");
    Instant change = Instant.parse("2026-01-16T00:00:00Z");
    ProrationService.Proration result =
        proration.prorate(Money.usd(3000), Money.usd(6000), start, end, change);
    assertEquals(1500, result.creditForUnusedOldPlan().cents());
    assertEquals(3000, result.chargeForNewPlan().cents());
    assertEquals(1500, result.netDue().cents());
  }

  @Test
  void downgradeProducesNegativeNetDue() {
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    Instant end = Instant.parse("2026-01-31T00:00:00Z");
    Instant change = Instant.parse("2026-01-16T00:00:00Z");
    ProrationService.Proration result =
        proration.prorate(Money.usd(6000), Money.usd(3000), start, end, change);
    assertEquals(-1500, result.netDue().cents());
  }

  @Test
  void changeOutsidePeriodIsRejected() {
    Instant start = Instant.parse("2026-01-01T00:00:00Z");
    Instant end = Instant.parse("2026-01-31T00:00:00Z");
    assertThrows(
        IllegalArgumentException.class,
        () -> proration.prorate(Money.usd(3000), Money.usd(6000), start, end, end));
  }

  @Test
  void moneyParsingIsExact() {
    assertEquals(1234, Money.parseUsd("12.34").cents());
    assertEquals(-500, Money.parseUsd("-5.00").cents());
    assertEquals(100, Money.parseUsd("1").cents());
    assertThrows(IllegalArgumentException.class, () -> Money.parseUsd("1.234"));
    assertThrows(IllegalArgumentException.class, () -> Money.parseUsd("abc"));
  }

  @Test
  void trialDetection() {
    Instant now = Instant.parse("2026-01-10T00:00:00Z");
    assertEquals(true, proration.isInTrial(now, Instant.parse("2026-01-15T00:00:00Z")));
    assertEquals(false, proration.isInTrial(now, Instant.parse("2026-01-05T00:00:00Z")));
    assertEquals(false, proration.isInTrial(now, null));
  }
}
