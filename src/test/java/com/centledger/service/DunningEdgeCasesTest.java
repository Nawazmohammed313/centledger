package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

/**
 * Dunning edges: the same invoice failing twice consumes one attempt, dunning a canceled
 * subscription is rejected, recovery is idempotent, and a payment for a canceled subscription never
 * resurrects it.
 */
@DataJpaTest
@Import({DunningService.class, ProrationService.class})
class DunningEdgeCasesTest {

  @Autowired DunningAttemptRepository attempts;
  @Autowired SubscriptionRepository subscriptions;
  @Autowired PlanRepository plans;
  @Autowired DunningService dunning;

  private Subscription activeSub(UUID tenantId) {
    Plan plan = plans.save(new Plan("growth", "Growth", 9900, "MONTH", 0));
    Subscription sub = subscriptions.save(new Subscription(tenantId, plan.getId(), null));
    sub.setStatus(SubscriptionStatus.ACTIVE);
    return subscriptions.save(sub);
  }

  @Test
  void sameInvoiceFailingTwiceConsumesOneAttempt() {
    UUID tenantId = UUID.randomUUID();
    Subscription sub = activeSub(tenantId);
    UUID invoiceId = UUID.randomUUID();
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    DunningAttempt first = dunning.recordFailure(tenantId, sub, invoiceId, "card_declined", now);
    DunningAttempt second =
        dunning.recordFailure(tenantId, sub, invoiceId, "card_declined", now.plusSeconds(3600));
    assertEquals(first.getId(), second.getId());
    assertEquals(1, attempts.countBySubscriptionId(sub.getId()));
    assertEquals(1, first.getAttemptNumber());
  }

  @Test
  void differentInvoicesConsumeSeparateAttempts() {
    UUID tenantId = UUID.randomUUID();
    Subscription sub = activeSub(tenantId);
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    dunning.recordFailure(tenantId, sub, UUID.randomUUID(), "card_declined", now);
    DunningAttempt second =
        dunning.recordFailure(
            tenantId, sub, UUID.randomUUID(), "card_declined", now.plusSeconds(86_400));
    assertEquals(2, second.getAttemptNumber());
    assertEquals(2, attempts.countBySubscriptionId(sub.getId()));
  }

  @Test
  void failureForCanceledSubscriptionIsRejected() {
    UUID tenantId = UUID.randomUUID();
    Subscription sub = activeSub(tenantId);
    sub.setStatus(SubscriptionStatus.CANCELED);
    subscriptions.save(sub);
    assertThrows(
        IllegalStateException.class,
        () ->
            dunning.recordFailure(
                tenantId,
                sub,
                UUID.randomUUID(),
                "card_declined",
                Instant.parse("2026-02-01T00:00:00Z")));
    assertEquals(0, attempts.countBySubscriptionId(sub.getId()));
  }

  @Test
  void recoveryIsIdempotent() {
    UUID tenantId = UUID.randomUUID();
    Subscription sub = activeSub(tenantId);
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    dunning.recordFailure(tenantId, sub, null, "card_declined", now);
    dunning.recordRecovery(tenantId, sub);
    assertEquals(SubscriptionStatus.ACTIVE, sub.getStatus());
    long attemptsAfterFirstRecovery = attempts.countBySubscriptionId(sub.getId());
    dunning.recordRecovery(tenantId, sub); // duplicate payment_succeeded
    assertEquals(attemptsAfterFirstRecovery, attempts.countBySubscriptionId(sub.getId()));
  }

  @Test
  void recoveryOfCanceledSubscriptionIsRejected() {
    UUID tenantId = UUID.randomUUID();
    Subscription sub = activeSub(tenantId);
    sub.setStatus(SubscriptionStatus.CANCELED);
    subscriptions.save(sub);
    assertThrows(IllegalStateException.class, () -> dunning.recordRecovery(tenantId, sub));
    assertEquals(SubscriptionStatus.CANCELED, sub.getStatus());
  }

  @Test
  void recoveryAfterExhaustionStillRestoresActive() {
    UUID tenantId = UUID.randomUUID();
    Subscription sub = activeSub(tenantId);
    Instant now = Instant.parse("2026-02-01T00:00:00Z");
    for (int i = 0; i < 4; i++) {
      dunning.recordFailure(tenantId, sub, null, "card_declined", now.plusSeconds(i * 86_400L));
    }
    assertEquals(SubscriptionStatus.UNPAID, sub.getStatus());
    dunning.recordRecovery(tenantId, sub);
    assertEquals(SubscriptionStatus.ACTIVE, sub.getStatus());
  }
}
