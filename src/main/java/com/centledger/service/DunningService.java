package com.centledger.service;

import com.centledger.model.DunningAttempt;
import com.centledger.model.Subscription;
import com.centledger.model.SubscriptionStatus;
import com.centledger.repository.Repositories.DunningAttemptRepository;
import com.centledger.repository.Repositories.SubscriptionRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Failed-payment recovery (dunning).
 *
 * <p>Schedule (documented, fixed): retry at +1 day, +3 days, +7 days after the failure, then the
 * subscription moves to UNPAID and dunning is exhausted. A successful payment at any point recovers
 * the subscription to ACTIVE and stops the sequence. Every step is recorded as a DunningAttempt row
 * so the recovery history is auditable.
 */
@Service
public class DunningService {

  /** Delays after the previous failure, in order. */
  public static final List<Duration> RETRY_SCHEDULE =
      List.of(Duration.ofDays(1), Duration.ofDays(3), Duration.ofDays(7));

  public static final int MAX_ATTEMPTS = RETRY_SCHEDULE.size();

  private final DunningAttemptRepository attempts;
  private final SubscriptionRepository subscriptions;

  public DunningService(DunningAttemptRepository attempts, SubscriptionRepository subscriptions) {
    this.attempts = attempts;
    this.subscriptions = subscriptions;
  }

  @Transactional
  public DunningAttempt recordFailure(
      UUID tenantId, Subscription subscription, UUID invoiceId, String failureReason, Instant now) {
    if (subscription.getStatus() == SubscriptionStatus.CANCELED
        || subscription.getStatus() == SubscriptionStatus.INCOMPLETE_EXPIRED) {
      // A canceled subscription cannot enter dunning (see
      // StripeWebhookService.handleInvoiceFailed, which also guards).
      throw new IllegalStateException(
          "cannot start dunning for a " + subscription.getStatus() + " subscription");
    }
    if (invoiceId != null) {
      // Same invoice failing twice (two distinct Stripe events for one
      // invoice, e.g. a retry and the final failure) must not consume
      // two dunning attempts: return the attempt already recorded.
      Optional<DunningAttempt> existing =
          attempts.findFirstBySubscriptionIdAndInvoiceId(subscription.getId(), invoiceId);
      if (existing.isPresent()) {
        return existing.get();
      }
    }
    int attemptNumber = (int) attempts.countBySubscriptionId(subscription.getId()) + 1;
    DunningAttempt.Outcome outcome;
    Instant nextRetry = null;
    if (attemptNumber <= MAX_ATTEMPTS) {
      outcome = DunningAttempt.Outcome.RETRY_SCHEDULED;
      nextRetry = now.plus(RETRY_SCHEDULE.get(attemptNumber - 1));
      subscription.setStatus(SubscriptionStatus.DUNNING);
    } else {
      outcome = DunningAttempt.Outcome.EXHAUSTED;
      subscription.setStatus(SubscriptionStatus.UNPAID);
    }
    subscription.touch();
    subscriptions.save(subscription);
    return attempts.save(
        new DunningAttempt(
            tenantId,
            subscription.getId(),
            invoiceId,
            attemptNumber,
            outcome,
            nextRetry,
            failureReason));
  }

  @Transactional
  public void recordRecovery(UUID tenantId, Subscription subscription) {
    if (subscription.getStatus() == SubscriptionStatus.CANCELED) {
      // A payment for a canceled subscription must not resurrect it.
      throw new IllegalStateException("cannot recover a CANCELED subscription to ACTIVE");
    }
    if (subscription.getStatus() != SubscriptionStatus.DUNNING
        && subscription.getStatus() != SubscriptionStatus.PAST_DUE
        && subscription.getStatus() != SubscriptionStatus.UNPAID) {
      // Already ACTIVE (e.g. a duplicate payment_succeeded after the
      // first one recovered it): recovery is a no-op, not a second
      // RECOVERED row inflating the attempt history.
      return;
    }
    subscription.setStatus(SubscriptionStatus.ACTIVE);
    subscription.touch();
    subscriptions.save(subscription);
    attempts.save(
        new DunningAttempt(
            tenantId,
            subscription.getId(),
            null,
            (int) attempts.countBySubscriptionId(subscription.getId()) + 1,
            DunningAttempt.Outcome.RECOVERED,
            null,
            null));
  }

  public static Instant nextRetryAfter(int attemptNumber, Instant failedAt) {
    if (attemptNumber < 1 || attemptNumber > MAX_ATTEMPTS) {
      return null;
    }
    return failedAt.plus(RETRY_SCHEDULE.get(attemptNumber - 1));
  }
}
