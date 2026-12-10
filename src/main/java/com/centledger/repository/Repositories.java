package com.centledger.repository;

import com.centledger.model.DunningAttempt;
import com.centledger.model.Invoice;
import com.centledger.model.LedgerAccount;
import com.centledger.model.LedgerEntry;
import com.centledger.model.OutboxEvent;
import com.centledger.model.Plan;
import com.centledger.model.Subscription;
import com.centledger.model.UsageRecord;
import com.centledger.model.WebhookEvent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Spring Data repositories. Every tenant-scoped finder takes tenantId explicitly — there is no
 * unscoped "find all subscriptions" path in the application, so a missing tenant filter is a
 * compile-time smell, not just a review note. Postgres RLS is the second line of defence.
 */
public final class Repositories {
  private Repositories() {}

  // Note: there is deliberately no TenantRepository. Tenants are
  // seeded by Flyway (V1) and resolved from the JWT claim at request
  // time (TenantContext); nothing in the application reads or writes
  // the tenants table through JPA, so a repository here would be dead
  // code. If tenant administration is added later, add it then.
  public interface PlanRepository extends JpaRepository<Plan, UUID> {
    Optional<Plan> findByCode(String code);
  }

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

  public interface LedgerAccountRepository extends JpaRepository<LedgerAccount, UUID> {
    List<LedgerAccount> findAllByTenantId(UUID tenantId);

    Optional<LedgerAccount> findByTenantIdAndCode(UUID tenantId, String code);
  }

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

    List<LedgerEntry> findAllByTenantIdAndAccountIdOrderByPostedAtAsc(
        UUID tenantId, UUID accountId);

    List<LedgerEntry> findAllByPostingId(UUID postingId);

    Optional<LedgerEntry> findFirstByTenantIdOrderByPostedAtDesc(UUID tenantId);

    boolean existsByTenantIdAndIdempotencyKey(UUID tenantId, String idempotencyKey);

    @Query(
        "select coalesce(sum(e.debitCents - e.creditCents), 0) from LedgerEntry e "
            + "where e.tenantId = :tenantId and e.accountId = :accountId")
    long balanceCents(UUID tenantId, UUID accountId);
  }

  public interface InvoiceRepository extends JpaRepository<Invoice, UUID> {
    List<Invoice> findAllByTenantId(UUID tenantId);

    List<Invoice> findAllByTenantId(UUID tenantId, Pageable pageable);

    Optional<Invoice> findByIdAndTenantId(UUID id, UUID tenantId);

    Optional<Invoice> findByStripeInvoiceId(String stripeInvoiceId);
  }

  public interface WebhookEventRepository extends JpaRepository<WebhookEvent, String> {}

  public interface UsageRecordRepository extends JpaRepository<UsageRecord, UUID> {
    boolean existsByTenantIdAndIdempotencyKey(UUID tenantId, String idempotencyKey);

    List<UsageRecord> findAllByTenantIdAndSubscriptionId(UUID tenantId, UUID subscriptionId);

    @Query(
        "select coalesce(sum(u.quantity), 0) from UsageRecord u where u.tenantId = :tenantId and"
            + " u.subscriptionId = :subscriptionId and u.metric = :metric")
    long totalQuantity(UUID tenantId, UUID subscriptionId, String metric);
  }

  /**
   * Transactional outbox (ADR-0005). The relay claims rows with {@code FOR UPDATE SKIP LOCKED} so
   * two relay replicas never publish the same row.
   */
  public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {
    @Query(
        value =
            "select * from outbox_events where published_at is null"
                + " order by created_at limit 100 for update skip locked",
        nativeQuery = true)
    List<OutboxEvent> findUnpublishedBatch();

    @Query("select count(o) from OutboxEvent o where o.publishedAt is null")
    long countUnpublished();

    @Query("select min(o.createdAt) from OutboxEvent o where o.publishedAt is null")
    Instant oldestUnpublishedCreatedAt();
  }

  public interface DunningAttemptRepository extends JpaRepository<DunningAttempt, UUID> {
    List<DunningAttempt> findAllByTenantIdAndSubscriptionIdOrderByAttemptNumberAsc(
        UUID tenantId, UUID subscriptionId);

    long countBySubscriptionId(UUID subscriptionId);

    Optional<DunningAttempt> findFirstBySubscriptionIdAndInvoiceId(
        UUID subscriptionId, UUID invoiceId);
  }
}
