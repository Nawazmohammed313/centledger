package com.centledger.repository;

import com.centledger.model.LedgerEntry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, UUID> {
  List<LedgerEntry> findAllByTenantIdOrderByPostedAtAsc(UUID tenantId);

  /**
   * Keyset page for the ledger audit trail: rows after {@code (after, afterId)} in {@code
   * (posted_at, id)} order, served from idx_ledger_entries_tenant_posted. The nil UUID is the
   * start-of-table id.
   */
  @Query(
      value =
          "select * from ledger_entries where tenant_id = :tenantId"
              + " and (posted_at, id) > (:after, :afterId) order by posted_at asc, id asc",
      nativeQuery = true)
  List<LedgerEntry> findPageAfter(
      @Param("tenantId") UUID tenantId,
      @Param("after") Instant after,
      @Param("afterId") UUID afterId,
      Pageable pageable);

  List<LedgerEntry> findAllByTenantIdAndAccountIdOrderByPostedAtAsc(UUID tenantId, UUID accountId);

  List<LedgerEntry> findAllByPostingId(UUID postingId);

  Optional<LedgerEntry> findFirstByTenantIdOrderByPostedAtDesc(UUID tenantId);

  boolean existsByTenantIdAndIdempotencyKey(UUID tenantId, String idempotencyKey);

  @Query(
      "select coalesce(sum(e.debitCents - e.creditCents), 0) from LedgerEntry e "
          + "where e.tenantId = :tenantId and e.accountId = :accountId")
  long balanceCents(@Param("tenantId") UUID tenantId, @Param("accountId") UUID accountId);
}
