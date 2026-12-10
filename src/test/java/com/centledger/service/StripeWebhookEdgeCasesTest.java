package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.model.SubscriptionStatus;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * Webhook decision edges, tested without Stripe network access: partial vs full vs zero-amount
 * payments, currency mismatch, out-of-order staleness, and unknown Stripe statuses.
 */
class StripeWebhookEdgeCasesTest {

  @Test
  void partialPaymentIsRecordedButNotMarkedPaid() {
    StripeWebhookService.PaymentApplication app =
        StripeWebhookService.applyPayment(10000, 4000, "USD", "USD");
    assertTrue(app.shouldApply());
    assertFalse(app.fullyPaid());
    assertEquals(4000, app.amountPaidCents());
  }

  @Test
  void fullPaymentIsMarkedPaid() {
    assertTrue(StripeWebhookService.applyPayment(10000, 10000, "USD", "USD").fullyPaid());
  }

  @Test
  void overpaymentIsMarkedPaid() {
    // Stripe amount_paid above the invoice amount (e.g. a rounding
    // difference upstream): the invoice is settled, not left OPEN.
    assertTrue(StripeWebhookService.applyPayment(10000, 12000, "USD", "USD").fullyPaid());
  }

  @Test
  void zeroAmountInvoiceIsPaidWithZeroPaid() {
    StripeWebhookService.PaymentApplication app =
        StripeWebhookService.applyPayment(0, 0, "USD", "USD");
    assertTrue(app.shouldApply());
    assertTrue(app.fullyPaid());
  }

  @Test
  void currencyMismatchIsNotApplied() {
    StripeWebhookService.PaymentApplication app =
        StripeWebhookService.applyPayment(10000, 10000, "USD", "EUR");
    assertFalse(app.shouldApply());
    assertFalse(app.fullyPaid());
  }

  @Test
  void missingStripeCurrencyFallsBackToApplying() {
    assertTrue(StripeWebhookService.applyPayment(10000, 10000, "USD", null).shouldApply());
  }

  @Test
  void currencyComparisonIsCaseInsensitive() {
    assertTrue(StripeWebhookService.applyPayment(10000, 10000, "USD", "usd").shouldApply());
  }

  @Test
  void staleEventIsOlderThanLastWriteMinusGrace() {
    Instant updatedAt = Instant.parse("2026-12-09T18:00:00Z");
    // An hour old: stale.
    assertTrue(StripeWebhookService.isStaleEvent(1_766_000_000L, updatedAt));
    // Same second: fresh.
    assertFalse(StripeWebhookService.isStaleEvent(updatedAt.getEpochSecond(), updatedAt));
    // 4 seconds older: inside the 5s grace, fresh.
    assertFalse(
        StripeWebhookService.isStaleEvent(updatedAt.minusSeconds(4).getEpochSecond(), updatedAt));
    // 6 seconds older: stale.
    assertTrue(
        StripeWebhookService.isStaleEvent(updatedAt.minusSeconds(6).getEpochSecond(), updatedAt));
  }

  @Test
  void nullCreatedOrUpdatedAtIsNeverStale() {
    assertFalse(StripeWebhookService.isStaleEvent(null, Instant.now()));
    assertFalse(StripeWebhookService.isStaleEvent(1_700_000_000L, null));
  }

  @Test
  void unknownStripeStatusThrowsInsteadOfGuessingPastDue() {
    assertThrows(
        IllegalArgumentException.class, () -> StripeWebhookService.mapStripeStatus("paused"));
    assertThrows(IllegalArgumentException.class, () -> StripeWebhookService.mapStripeStatus(""));
  }

  @Test
  void allKnownStripeStatusesMap() {
    assertEquals(SubscriptionStatus.TRIALING, StripeWebhookService.mapStripeStatus("trialing"));
    assertEquals(SubscriptionStatus.ACTIVE, StripeWebhookService.mapStripeStatus("active"));
    assertEquals(SubscriptionStatus.PAST_DUE, StripeWebhookService.mapStripeStatus("past_due"));
    assertEquals(SubscriptionStatus.UNPAID, StripeWebhookService.mapStripeStatus("unpaid"));
    assertEquals(SubscriptionStatus.CANCELED, StripeWebhookService.mapStripeStatus("canceled"));
    assertEquals(SubscriptionStatus.INCOMPLETE, StripeWebhookService.mapStripeStatus("incomplete"));
    assertEquals(
        SubscriptionStatus.INCOMPLETE_EXPIRED,
        StripeWebhookService.mapStripeStatus("incomplete_expired"));
  }
}
