package com.centledger.service;

import com.centledger.model.Plan;
import com.centledger.model.Subscription;
import com.centledger.model.SubscriptionStatus;
import com.centledger.repository.Repositories.PlanRepository;
import com.centledger.repository.Repositories.SubscriptionRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Subscription lifecycle: create (with trial), prorated plan change, cancel. Stripe is the payment
 * source of truth for charges; this service is the local state machine and the ledger is the record
 * of what was billed. See docs/architecture.md for the state machine.
 */
@Service
public class SubscriptionService {

  private final SubscriptionRepository subscriptions;
  private final PlanRepository plans;
  private final ProrationService proration;

  public SubscriptionService(
      SubscriptionRepository subscriptions, PlanRepository plans, ProrationService proration) {
    this.subscriptions = subscriptions;
    this.plans = plans;
    this.proration = proration;
  }

  @Transactional
  public Subscription create(UUID tenantId, String planCode, Instant now) {
    Plan plan =
        plans
            .findByCode(planCode)
            .orElseThrow(() -> new IllegalArgumentException("unknown plan: " + planCode));
    Instant trialEnds =
        plan.getTrialDays() > 0 ? now.plus(Duration.ofDays(plan.getTrialDays())) : null;
    Subscription sub = new Subscription(tenantId, plan.getId(), trialEnds);
    sub.setStatus(trialEnds != null ? SubscriptionStatus.TRIALING : SubscriptionStatus.ACTIVE);
    sub.setCurrentPeriodStart(now);
    sub.setCurrentPeriodEnd(now.plus(Duration.ofDays(30)));
    return subscriptions.save(sub);
  }

  /** Prorated plan change inside the current period. Returns the proration. */
  @Transactional
  public ProrationService.Proration changePlan(
      UUID tenantId, UUID subscriptionId, String newPlanCode, Instant now) {
    Subscription sub =
        subscriptions
            .findByIdAndTenantId(subscriptionId, tenantId)
            .orElseThrow(() -> new IllegalArgumentException("subscription not found for tenant"));
    if (sub.getStatus() == SubscriptionStatus.CANCELED) {
      throw new IllegalStateException("cannot change plan: subscription is CANCELED");
    }
    if (sub.getCurrentPeriodStart() == null || sub.getCurrentPeriodEnd() == null) {
      throw new IllegalStateException("subscription has no billing period to prorate");
    }
    Plan oldPlan =
        plans
            .findById(sub.getPlanId())
            .orElseThrow(() -> new IllegalStateException("subscription references unknown plan"));
    Plan newPlan =
        plans
            .findByCode(newPlanCode)
            .orElseThrow(() -> new IllegalArgumentException("unknown plan: " + newPlanCode));
    if (proration.isInTrial(now, sub.getTrialEndsAt())) {
      // In trial: switch plans, nothing is owed yet.
      sub.setPlanId(newPlan.getId());
      sub.touch();
      subscriptions.save(sub);
      return new ProrationService.Proration(Money.usd(0), Money.usd(0), Money.usd(0));
    }
    ProrationService.Proration result =
        proration.prorate(
            Money.usd(oldPlan.getPriceCents()),
            Money.usd(newPlan.getPriceCents()),
            sub.getCurrentPeriodStart(),
            sub.getCurrentPeriodEnd(),
            now);
    sub.setPlanId(newPlan.getId());
    sub.touch();
    subscriptions.save(sub);
    return result;
  }

  @Transactional
  public Subscription cancel(UUID tenantId, UUID subscriptionId, boolean immediately) {
    Subscription sub =
        subscriptions
            .findByIdAndTenantId(subscriptionId, tenantId)
            .orElseThrow(() -> new IllegalArgumentException("subscription not found for tenant"));
    if (sub.getStatus() == SubscriptionStatus.CANCELED) {
      // Cancelling twice is a no-op, not an error: retries of the same
      // cancel request must be safe.
      return sub;
    }
    if (immediately) {
      sub.setStatus(SubscriptionStatus.CANCELED);
    } else {
      sub.setCancelAtPeriodEnd(true);
    }
    sub.touch();
    return subscriptions.save(sub);
  }
}
