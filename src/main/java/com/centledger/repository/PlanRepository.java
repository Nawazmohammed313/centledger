package com.centledger.repository;

import com.centledger.model.Plan;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Spring Data repositories. Every tenant-scoped finder takes tenantId explicitly — there is no
 * unscoped "find all subscriptions" path in the application, so a missing tenant filter is a
 * compile-time smell, not just a review note. Postgres RLS is the second line of defence.
 *
 * <p>Top-level interfaces, not nested in a holder class: Spring Data only discovers nested
 * repository interfaces when {@code considerNestedRepositories} is enabled, which it is not by
 * default — nested interfaces are silently ignored and no repository bean is created.
 */
public interface PlanRepository extends JpaRepository<Plan, UUID> {
  Optional<Plan> findByCode(String code);
}
