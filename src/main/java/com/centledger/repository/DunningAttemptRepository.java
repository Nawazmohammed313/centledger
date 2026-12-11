package com.centledger.repository;

import com.centledger.model.DunningAttempt;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DunningAttemptRepository extends JpaRepository<DunningAttempt, UUID> {
  List<DunningAttempt> findAllByTenantIdAndSubscriptionIdOrderByAttemptNumberAsc(
      UUID tenantId, UUID subscriptionId);

  long countBySubscriptionId(UUID subscriptionId);

  Optional<DunningAttempt> findFirstBySubscriptionIdAndInvoiceId(
      UUID subscriptionId, UUID invoiceId);
}
