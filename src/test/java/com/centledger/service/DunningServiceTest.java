package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.centledger.model.DunningAttempt;
import com.centledger.model.Plan;
import com.centledger.model.Subscription;
import com.centledger.model.SubscriptionStatus;
import com.centledger.repository.Repositories.DunningAttemptRepository;
import com.centledger.repository.Repositories.PlanRepository;
import com.centledger.repository.Repositories.SubscriptionRepository;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

/** Dunning schedule: retries at +1d, +3d, +7d, then UNPAID; recovery restores ACTIVE. */
@DataJpaTest
@Import({DunningService.class, ProrationService.class})
class DunningServiceTest {

  @Autowired DunningAttemptRepository attempts;
  @Autowired SubscriptionRepository subscriptions;
  @Autowired PlanRepository plans;
  @Autowired DunningService dunning;

  @Test
  void scheduleIsOneThreeSevenDaysThenExhausted() {
    Instant failedAt = Instant.parse("2026-01-01T00:00:00Z");
    assertEquals(failedAt.plusSeconds(86_400), DunningService.nextRetryAfter(1, failedAt));
    assertEquals(failedAt.plusSeconds(3 * 86_400), DunningService.nextRetryAfter(2, failedAt));
    assertEquals(failedAt.plusSeconds(7 * 86_400), DunningService.nextRetryAfter(3, failedAt));
    assertNull(DunningService.nextRetryAfter(4, failedAt));
  }

  @Test
  void threeFailuresThenUnpaidAndRecoveryRestoresActive() {
    UUID tenantId = UUID.randomUUID();
    Plan plan = plans.save(new Plan("growth", "Growth", 9900, "MONTH", 14));
    Subscription sub = subscriptions.save(new Subscription(tenantId, plan.getId(), null));
    Instant now = Instant.parse("2026-02-01T00:00:00Z");

    DunningAttempt first = dunning.recordFailure(tenantId, sub, null, "card_declined", now);
    assertEquals(DunningAttempt.Outcome.RETRY_SCHEDULED, first.getOutcome());
    assertEquals(SubscriptionStatus.DUNNING, sub.getStatus());
    dunning.recordFailure(tenantId, sub, null, "card_declined", now.plusSeconds(86_400));
    dunning.recordFailure(tenantId, sub, null, "card_declined", now.plusSeconds(4 * 86_400));
    DunningAttempt last =
        dunning.recordFailure(tenantId, sub, null, "card_declined", now.plusSeconds(11 * 86_400));
    assertEquals(DunningAttempt.Outcome.EXHAUSTED, last.getOutcome());
    assertEquals(SubscriptionStatus.UNPAID, sub.getStatus());

    dunning.recordRecovery(tenantId, sub);
    assertEquals(SubscriptionStatus.ACTIVE, sub.getStatus());
  }
}
