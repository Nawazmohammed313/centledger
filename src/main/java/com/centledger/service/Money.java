package com.centledger.service;

import java.util.Objects;

/**
 * Money as integer minor units (cents for USD). Never use floating point for money in this
 * codebase. Amounts are signed: a negative value is a credit / refund direction, never a separate
 * sign flag.
 */
public record Money(long cents, String currency) {

  public Money {
    Objects.requireNonNull(currency, "currency");
    if (currency.length() != 3) {
      throw new IllegalArgumentException("currency must be a 3-letter ISO code");
    }
    currency = currency.toUpperCase();
  }

  public static Money usd(long cents) {
    return new Money(cents, "USD");
  }

  /** Parse a decimal string like "12.34" exactly, without floating point. */
  public static Money parseUsd(String decimal) {
    String s = decimal.trim();
    boolean negative = s.startsWith("-");
    if (negative || s.startsWith("+")) {
      s = s.substring(1);
    }
    String[] parts = s.split("\\.", -1);
    if (parts.length > 2
        || !parts[0].matches("\\d+")
        || (parts.length == 2 && !parts[1].matches("\\d{1,2}"))) {
      throw new IllegalArgumentException("invalid money amount: " + decimal);
    }
    long whole = Long.parseLong(parts[0]);
    long fraction = parts.length == 2 ? Long.parseLong((parts[1] + "00").substring(0, 2)) : 0;
    long cents = Math.addExact(Math.multiplyExact(whole, 100), fraction);
    return usd(negative ? -cents : cents);
  }

  public Money add(Money other) {
    requireSameCurrency(other);
    return new Money(Math.addExact(cents, other.cents), currency);
  }

  public Money subtract(Money other) {
    requireSameCurrency(other);
    return new Money(Math.subtractExact(cents, other.cents), currency);
  }

  public Money negate() {
    return new Money(Math.negateExact(cents), currency);
  }

  public boolean isZero() {
    return cents == 0;
  }

  public boolean isNegative() {
    return cents < 0;
  }

  private void requireSameCurrency(Money other) {
    if (!currency.equals(other.currency)) {
      throw new IllegalArgumentException(
          "currency mismatch: " + currency + " vs " + other.currency);
    }
  }

  @Override
  public String toString() {
    return String.format("%s %d.%02d", currency, cents / 100, Math.abs(cents % 100));
  }
}
