package com.centledger.service;

import com.centledger.model.LedgerEntry;
import com.centledger.repository.LedgerAccountRepository;
import com.centledger.repository.LedgerEntryRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Double-entry posting. The rules, in order: 1. Postings go through a {@link LedgerTemplate}
 * (ADR-0011): the template is verified to sum to zero for every combination of input amounts, and
 * the posting is written in one database transaction. The low-level {@link #post} with explicit
 * legs is the primitive the template path and reversals both use; it re-checks the balance before
 * writing. 2. Debits must equal credits, to the cent, or nothing is written. 3. Every leg is a
 * separate LedgerEntry row; legs share a postingId. 4. Entries are hash-chained in posting order
 * (see HashChainService). 5. Replaying an idempotency key returns the original postingId and writes
 * nothing new — and stages no event. 6. A fresh posting stages a {@code ledger.posting.created}
 * event into the transactional outbox in the <em>same</em> transaction (ADR-0012, the Adyen PAL
 * pattern): the event row commits or rolls back with the posting, and the relay publishes it to
 * Kafka afterwards. 7. No update/delete path exists for posted entries.
 */
@Service
public class LedgerService {

  public record Leg(UUID accountId, long debitCents, long creditCents) {
    public Leg {
      if (debitCents < 0 || creditCents < 0) {
        throw new IllegalArgumentException(
            "leg amounts must be >= 0 (a negative leg is not a reversal)");
      }
      if (debitCents > 0 && creditCents > 0) {
        throw new IllegalArgumentException("a leg cannot be both debit and credit");
      }
      if (debitCents == 0 && creditCents == 0) {
        throw new IllegalArgumentException("a leg must move money");
      }
    }

    public static Leg debit(UUID accountId, long cents) {
      return new Leg(accountId, cents, 0);
    }

    public static Leg credit(UUID accountId, long cents) {
      return new Leg(accountId, 0, cents);
    }
  }

  private final LedgerEntryRepository entries;
  private final LedgerAccountRepository accounts;
  private final HashChainService hashChain;
  private final BillingEventPublisher events;

  public LedgerService(
      LedgerEntryRepository entries,
      LedgerAccountRepository accounts,
      HashChainService hashChain,
      BillingEventPublisher events) {
    this.entries = entries;
    this.accounts = accounts;
    this.hashChain = hashChain;
    this.events = events;
  }

  /**
   * Post through a named double-entry template (ADR-0011). The template is verified sum-to-zero
   * before any leg is built, and the whole posting — legs plus the outbox event row — commits in
   * one transaction. {@code amountsCents} maps template amount names to integer cents; {@code
   * accountsByRole} maps template account roles to the tenant's account ids.
   */
  @Transactional
  public UUID postWithTemplate(
      UUID tenantId,
      String templateName,
      Map<String, Long> amountsCents,
      Map<String, UUID> accountsByRole,
      String memo,
      String idempotencyKey) {
    return postWithTemplate(
        tenantId, templateName, amountsCents, accountsByRole, memo, idempotencyKey, "USD");
  }

  /** Post through a template in an explicit currency. */
  @Transactional
  public UUID postWithTemplate(
      UUID tenantId,
      String templateName,
      Map<String, Long> amountsCents,
      Map<String, UUID> accountsByRole,
      String memo,
      String idempotencyKey,
      String currency) {
    LedgerTemplate template = LedgerTemplates.require(templateName);
    List<Leg> legs = template.expand(amountsCents, accountsByRole);
    return post(tenantId, legs, memo, idempotencyKey, currency);
  }

  /** Post in USD (the v0.1 default currency). */
  @Transactional
  public UUID post(UUID tenantId, List<Leg> legs, String memo, String idempotencyKey) {
    return post(tenantId, legs, memo, idempotencyKey, "USD");
  }

  /**
   * Post in an explicit currency. The currency is part of the hashed canonical bytes, so a EUR
   * posting can never be mistaken for a USD one by verifyChain, and legs are never silently mixed
   * across currencies (all legs of one posting share its currency).
   */
  @Transactional
  public UUID post(
      UUID tenantId, List<Leg> legs, String memo, String idempotencyKey, String currency) {
    validatePosting(legs, currency);
    if (idempotencyKey != null) {
      Optional<UUID> existing = findExistingPostingId(tenantId, idempotencyKey);
      if (existing.isPresent()) {
        return existing.get();
      }
    }
    UUID postingId = UUID.randomUUID();
    writeLegs(tenantId, legs, memo, idempotencyKey, currency, postingId);
    // Same transaction as the legs (ADR-0012): if the posting rolls back,
    // the event row rolls back with it — no dual-write window.
    long amountCents = legs.stream().mapToLong(Leg::debitCents).sum();
    events.publishLedgerPosting(tenantId, postingId, amountCents);
    return postingId;
  }

  /** Fails fast, before anything is written, on any invalid posting. */
  private void validatePosting(List<Leg> legs, String currency) {
    if (currency == null || !currency.matches("[A-Z]{3}")) {
      throw new IllegalArgumentException("currency must be a 3-letter ISO code");
    }
    if (legs == null || legs.size() < 2) {
      throw new IllegalArgumentException("a posting needs at least two legs");
    }
    long debits = legs.stream().mapToLong(Leg::debitCents).sum();
    long credits = legs.stream().mapToLong(Leg::creditCents).sum();
    if (debits != credits) {
      throw new UnbalancedPostingException(
          "unbalanced posting: debits=" + debits + " credits=" + credits);
    }
    if (debits == 0) {
      throw new IllegalArgumentException("zero-amount posting");
    }
  }

  /** The posting id of an earlier posting with this idempotency key, if one exists. */
  private Optional<UUID> findExistingPostingId(UUID tenantId, String idempotencyKey) {
    if (!entries.existsByTenantIdAndIdempotencyKey(tenantId, idempotencyKey)) {
      return Optional.empty();
    }
    Optional<UUID> existing =
        entries.findAllByTenantIdOrderByPostedAtAsc(tenantId).stream()
            .filter(e -> idempotencyKey.equals(e.getIdempotencyKey()))
            .findFirst()
            .map(LedgerEntry::getPostingId);
    if (existing.isEmpty()) {
      throw new IllegalStateException("idempotency key recorded without posting");
    }
    return existing;
  }

  /** Validates the accounts, then writes one hash-chained row per leg. */
  private void writeLegs(
      UUID tenantId,
      List<Leg> legs,
      String memo,
      String idempotencyKey,
      String currency,
      UUID postingId) {
    for (Leg leg : legs) {
      accounts
          .findById(leg.accountId())
          .filter(a -> a.getTenantId().equals(tenantId))
          .orElseThrow(
              () ->
                  new IllegalArgumentException("account not found for tenant: " + leg.accountId()));
    }
    String previousHash =
        entries
            .findFirstByTenantIdOrderByPostedAtDesc(tenantId)
            .map(LedgerEntry::getEntryHash)
            .orElse(HashChainService.GENESIS_PREVIOUS_HASH);
    for (Leg leg : legs) {
      // Fix id and postedAt first, then hash exactly those stored values,
      // so verifyChain() can recompute the hash byte-for-byte.
      UUID entryId = UUID.randomUUID();
      Instant postedAt = Instant.now();
      String hash =
          hashChain.entryHash(
              previousHash,
              tenantId.toString(),
              entryId.toString(),
              leg.accountId().toString(),
              leg.debitCents(),
              leg.creditCents(),
              currency,
              memo,
              postedAt.toString());
      LedgerEntry entry =
          new LedgerEntry(
              entryId,
              postedAt,
              tenantId,
              postingId,
              leg.accountId(),
              leg.debitCents(),
              leg.creditCents(),
              memo,
              previousHash,
              hash,
              idempotencyKey);
      entry.setCurrency(currency);
      entries.save(entry);
      previousHash = hash;
    }
  }

  /**
   * Post a reversal of an earlier posting (refund / credit). Every leg is swapped debit &lt;-&gt;
   * credit in the original posting's currency, so the pair nets to zero while both postings stay in
   * the audit trail — a refund never deletes or edits the original entry.
   */
  @Transactional
  public UUID postReversal(
      UUID tenantId, UUID originalPostingId, String memo, String idempotencyKey) {
    List<LedgerEntry> original = entries.findAllByPostingId(originalPostingId);
    if (original.isEmpty()) {
      throw new IllegalArgumentException("original posting not found: " + originalPostingId);
    }
    String currency = original.get(0).getCurrency();
    List<Leg> reversed =
        original.stream()
            .map(
                e ->
                    e.getDebitCents() > 0
                        ? Leg.credit(e.getAccountId(), e.getDebitCents())
                        : Leg.debit(e.getAccountId(), e.getCreditCents()))
            .toList();
    return post(tenantId, reversed, memo, idempotencyKey, currency);
  }

  /** Net balance of one account in cents: debits minus credits. */
  @Transactional(readOnly = true)
  public long balanceCents(UUID tenantId, UUID accountId) {
    return entries.balanceCents(tenantId, accountId);
  }

  /** Recompute the hash chain for a tenant; false means tampering / a gap. */
  @Transactional(readOnly = true)
  public boolean verifyChain(UUID tenantId) {
    List<LedgerEntry> ordered = entries.findAllByTenantIdOrderByPostedAtAsc(tenantId);
    String previous = HashChainService.GENESIS_PREVIOUS_HASH;
    for (LedgerEntry e : ordered) {
      if (!e.getPreviousHash().equals(previous)) {
        return false;
      }
      String recomputed =
          hashChain.entryHash(
              e.getPreviousHash(),
              tenantId.toString(),
              e.getId().toString(),
              e.getAccountId().toString(),
              e.getDebitCents(),
              e.getCreditCents(),
              e.getCurrency(),
              e.getMemo(),
              e.getPostedAt().toString());
      if (!recomputed.equals(e.getEntryHash())) {
        return false;
      }
      previous = e.getEntryHash();
    }
    return true;
  }

  public static class UnbalancedPostingException extends IllegalArgumentException {
    public UnbalancedPostingException(String message) {
      super(message);
    }
  }
}
