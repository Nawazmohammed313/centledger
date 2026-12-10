package com.centledger.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Proration for mid-cycle plan changes.
 *
 * <p>Rule (documented, deterministic, no floating point): the unused portion of the current plan is
 * credited and the remaining portion of the new plan is charged, both pro-rated by whole seconds
 * remaining in the billing period. Rounding is half-up on the final cent, applied once per leg, so
 * the two legs are independently auditable in the ledger.
 *
 * <p>Example: $30.00/mo plan, 15 of 30 days left -> credit $15.00.
 */
public class ProrationService {

  public record Proration(Money creditForUnusedOldPlan, Money chargeForNewPlan, Money netDue) {}

  public Proration prorate(
      Money oldMonthlyPrice,
      Money newMonthlyPrice,
      Instant periodStart,
      Instant periodEnd,
      Instant changeAt) {
    if (oldMonthlyPrice.cents() < 0 || newMonthlyPrice.cents() < 0) {
      throw new IllegalArgumentException("plan prices must be >= 0");
    }
    if (periodStart == null || periodEnd == null || changeAt == null) {
      throw new IllegalArgumentException("billing period and change time must not be null");
    }
    // changeAt == periodStart is allowed (full period remains: the
    // change is effectively the whole period at the new price). changeAt
    // == periodEnd is rejected: nothing remains to prorate, and silently
    // returning a zero net would hide a caller that meant "next period".
    if (changeAt.isBefore(periodStart) || !changeAt.isBefore(periodEnd)) {
      throw new IllegalArgumentException("changeAt must be inside the billing period");
    }
    if (!oldMonthlyPrice.currency().equals(newMonthlyPrice.currency())) {
      throw new IllegalArgumentException("currency mismatch");
    }
    long totalSeconds = ChronoUnit.SECONDS.between(periodStart, periodEnd);
    long remainingSeconds = ChronoUnit.SECONDS.between(changeAt, periodEnd);
    if (totalSeconds <= 0 || remainingSeconds < 0) {
      throw new IllegalArgumentException("invalid billing period");
    }
    // (amount * remaining) / total, rounded half-up, in integer arithmetic.
    long credit =
        roundHalfUpDiv(Math.multiplyExact(oldMonthlyPrice.cents(), remainingSeconds), totalSeconds);
    long charge =
        roundHalfUpDiv(Math.multiplyExact(newMonthlyPrice.cents(), remainingSeconds), totalSeconds);
    Money creditMoney = new Money(credit, oldMonthlyPrice.currency());
    Money chargeMoney = new Money(charge, newMonthlyPrice.currency());
    return new Proration(creditMoney, chargeMoney, chargeMoney.subtract(creditMoney));
  }

  /** Half-up division for non-negative values; amounts here are >= 0. */
  static long roundHalfUpDiv(long numerator, long denominator) {
    return (numerator + denominator / 2) / denominator;
  }

  /** Trial handling: a subscription still in trial owes nothing until the trial ends. */
  public boolean isInTrial(Instant now, Instant trialEndsAt) {
    return trialEndsAt != null && now.isBefore(trialEndsAt);
  }

  /**
   * Credit owed on mid-period cancellation: the unused remainder of the current plan. Cancelling at
   * period start refunds the whole period; cancelling at period end refunds nothing (and is
   * rejected here — cancel at period end through the subscription's cancelAtPeriodEnd flag instead,
   * which needs no proration).
   */
  public Money cancelCredit(
      Money monthlyPrice, Instant periodStart, Instant periodEnd, Instant cancelAt) {
    if (monthlyPrice.cents() < 0) {
      throw new IllegalArgumentException("plan price must be >= 0");
    }
    if (cancelAt.isBefore(periodStart) || !cancelAt.isBefore(periodEnd)) {
      throw new IllegalArgumentException("cancelAt must be inside the billing period");
    }
    long totalSeconds = ChronoUnit.SECONDS.between(periodStart, periodEnd);
    long remainingSeconds = ChronoUnit.SECONDS.between(cancelAt, periodEnd);
    if (totalSeconds <= 0 || remainingSeconds < 0) {
      throw new IllegalArgumentException("invalid billing period");
    }
    long credit =
        roundHalfUpDiv(Math.multiplyExact(monthlyPrice.cents(), remainingSeconds), totalSeconds);
    return new Money(credit, monthlyPrice.currency());
  }
}
