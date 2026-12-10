package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.model.Plan;
import com.centledger.model.Subscription;
import com.centledger.repository.Repositories.PlanRepository;
import com.centledger.repository.Repositories.SubscriptionRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

/**
 * Tenant isolation at the repository layer: a lookup scoped to tenant B must never return tenant
 * A's subscription, even when the id is known. Postgres RLS (V1__init.sql) is the second layer;
 * this is the first.
 */
@DataJpaTest
@Import({SubscriptionService.class, ProrationService.class})
class TenantIsolationTest {

  @Autowired SubscriptionRepository subscriptions;
  @Autowired PlanRepository plans;
  @Autowired SubscriptionService service;

  @Test
  void crossTenantLookupReturnsEmpty() {
    UUID tenantA = UUID.randomUUID();
    UUID tenantB = UUID.randomUUID();
    Plan plan = plans.save(new Plan("starter", "Starter", 2900, "MONTH", 14));
    Subscription sub = subscriptions.save(new Subscription(tenantA, plan.getId(), null));

    assertTrue(subscriptions.findByIdAndTenantId(sub.getId(), tenantB).isEmpty());
    assertTrue(subscriptions.findByIdAndTenantId(sub.getId(), tenantA).isPresent());
    assertEquals(1, subscriptions.findAllByTenantId(tenantA).size());
    assertEquals(0, subscriptions.findAllByTenantId(tenantB).size());
  }

  @Test
  void planChangeForAnotherTenantIsRejected() {
    UUID tenantA = UUID.randomUUID();
    UUID tenantB = UUID.randomUUID();
    plans.save(new Plan("starter", "Starter", 2900, "MONTH", 0));
    plans.save(new Plan("growth", "Growth", 9900, "MONTH", 0));
    Subscription sub =
        subscriptions.save(
            new Subscription(tenantA, plans.findByCode("starter").orElseThrow().getId(), null));
    org.junit.jupiter.api.Assertions.assertThrows(
        IllegalArgumentException.class,
        () -> service.changePlan(tenantB, sub.getId(), "growth", java.time.Instant.now()));
  }
}
