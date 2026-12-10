package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.model.Plan;
import com.centledger.model.Subscription;
import com.centledger.model.SubscriptionStatus;
import com.centledger.repository.Repositories.PlanRepository;
import com.centledger.repository.Repositories.SubscriptionRepository;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

/** Subscription-service edges: canceled plan change, missing period, idempotent cancel. */
@DataJpaTest
@Import({SubscriptionService.class, ProrationService.class})
class SubscriptionServiceEdgeCasesTest {

  @Autowired PlanRepository plans;
  @Autowired SubscriptionRepository subscriptions;
  @Autowired SubscriptionService service;

  private Plan plan(String code, long priceCents, int trialDays) {
    return plans.save(new Plan(code, "Plan " + code, priceCents, "MONTH", trialDays));
  }

  private Subscription subWithPeriod(UUID tenantId, UUID planId, SubscriptionStatus status) {
    Subscription sub = subscriptions.save(new Subscription(tenantId, planId, null));
    sub.setStatus(status);
    sub.setCurrentPeriodStart(Instant.parse("2026-01-01T00:00:00Z"));
    sub.setCurrentPeriodEnd(Instant.parse("2026-01-31T00:00:00Z"));
    return subscriptions.save(sub);
  }

  @Test
  void changePlanOnCanceledSubscriptionIsRejected() {
    UUID tenantId = UUID.randomUUID();
    Plan oldPlan = plan("old", 3000, 0);
    Plan newPlan = plan("new", 6000, 0);
    Subscription sub = subWithPeriod(tenantId, oldPlan.getId(), SubscriptionStatus.CANCELED);
    assertThrows(
        IllegalStateException.class,
        () ->
            service.changePlan(
                tenantId, sub.getId(), newPlan.getCode(), Instant.parse("2026-01-16T00:00:00Z")));
  }

  @Test
  void changePlanWithoutBillingPeriodIsRejected() {
    UUID tenantId = UUID.randomUUID();
    Plan oldPlan = plan("old", 3000, 0);
    plan("new", 6000, 0);
    Subscription sub = subscriptions.save(new Subscription(tenantId, oldPlan.getId(), null));
    sub.setStatus(SubscriptionStatus.ACTIVE);
    subscriptions.save(sub);
    assertThrows(
        IllegalStateException.class,
        () ->
            service.changePlan(
                tenantId, sub.getId(), "new", Instant.parse("2026-01-16T00:00:00Z")));
  }

  @Test
  void cancelTwiceIsIdempotent() {
    UUID tenantId = UUID.randomUUID();
    Plan p = plan("growth", 9900, 0);
    Subscription created =
        service.create(tenantId, p.getCode(), Instant.parse("2026-01-01T00:00:00Z"));
    assertEquals(SubscriptionStatus.ACTIVE, created.getStatus());
    Subscription first = service.cancel(tenantId, created.getId(), true);
    assertEquals(SubscriptionStatus.CANCELED, first.getStatus());
    Subscription second = service.cancel(tenantId, created.getId(), true);
    assertEquals(SubscriptionStatus.CANCELED, second.getStatus());
  }

  @Test
  void cancelAtPeriodEndKeepsSubscriptionActive() {
    UUID tenantId = UUID.randomUUID();
    Plan p = plan("growth", 9900, 0);
    Subscription created =
        service.create(tenantId, p.getCode(), Instant.parse("2026-01-01T00:00:00Z"));
    Subscription result = service.cancel(tenantId, created.getId(), false);
    assertEquals(SubscriptionStatus.ACTIVE, result.getStatus());
    assertTrue(result.isCancelAtPeriodEnd());
  }

  @Test
  void changePlanInTrialIsFree() {
    UUID tenantId = UUID.randomUUID();
    Plan oldPlan = plan("old", 3000, 14);
    Plan newPlan = plan("new", 6000, 14);
    Subscription trialSub =
        subscriptions.save(
            new Subscription(tenantId, oldPlan.getId(), Instant.parse("2026-01-20T00:00:00Z")));
    trialSub.setStatus(SubscriptionStatus.TRIALING);
    trialSub.setCurrentPeriodStart(Instant.parse("2026-01-01T00:00:00Z"));
    trialSub.setCurrentPeriodEnd(Instant.parse("2026-01-31T00:00:00Z"));
    subscriptions.save(trialSub);
    ProrationService.Proration result =
        service.changePlan(
            tenantId, trialSub.getId(), newPlan.getCode(), Instant.parse("2026-01-10T00:00:00Z"));
    assertEquals(0, result.netDue().cents());
    assertEquals(
        newPlan.getId(), subscriptions.findById(trialSub.getId()).orElseThrow().getPlanId());
  }
}
