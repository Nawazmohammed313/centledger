package com.centledger.repository;

import com.centledger.model.LedgerAccount;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LedgerAccountRepository extends JpaRepository<LedgerAccount, UUID> {
  List<LedgerAccount> findAllByTenantId(UUID tenantId);

  Optional<LedgerAccount> findByTenantIdAndCode(UUID tenantId, String code);
}
