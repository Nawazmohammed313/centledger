package com.centledger.repository;

import com.centledger.model.UsageRecord;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UsageRecordRepository extends JpaRepository<UsageRecord, UUID> {
  boolean existsByTenantIdAndIdempotencyKey(UUID tenantId, String idempotencyKey);

  List<UsageRecord> findAllByTenantIdAndSubscriptionId(UUID tenantId, UUID subscriptionId);

  @Query(
      "select coalesce(sum(u.quantity), 0) from UsageRecord u where u.tenantId = :tenantId and"
          + " u.subscriptionId = :subscriptionId and u.metric = :metric")
  long totalQuantity(
      @Param("tenantId") UUID tenantId,
      @Param("subscriptionId") UUID subscriptionId,
      @Param("metric") String metric);
}
