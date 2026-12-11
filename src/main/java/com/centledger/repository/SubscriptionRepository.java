package com.centledger.repository;

import com.centledger.model.Subscription;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SubscriptionRepository extends JpaRepository<Subscription, UUID> {
  List<Subscription> findAllByTenantId(UUID tenantId);

  List<Subscription> findAllByTenantId(UUID tenantId, Pageable pageable);

  /**
   * Keyset page: rows after {@code (after, afterId)} in {@code (created_at, id)} order. The nil
   * UUID is the start-of-table id. Served from the (tenant_id, created_at) index family.
   */
  @Query(
      value =
          "select * from subscriptions where tenant_id = :tenantId"
              + " and (created_at, id) > (:after, :afterId) order by created_at asc, id asc",
      nativeQuery = true)
  List<Subscription> findPageAfter(
      @Param("tenantId") UUID tenantId,
      @Param("after") Instant after,
      @Param("afterId") UUID afterId,
      Pageable pageable);

  Optional<Subscription> findByIdAndTenantId(UUID id, UUID tenantId);

  Optional<Subscription> findByStripeSubscriptionId(String stripeSubscriptionId);

  List<Subscription> findAllByStatus(com.centledger.model.SubscriptionStatus status);
}
