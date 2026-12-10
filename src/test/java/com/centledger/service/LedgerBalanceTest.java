package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.model.LedgerAccount;
import com.centledger.model.LedgerEntry;
import com.centledger.repository.Repositories.LedgerAccountRepository;
import com.centledger.repository.Repositories.LedgerEntryRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

/**
 * Ledger invariants, against an in-memory database: balanced postings only, balances reconcile to
 * the cent, the hash chain verifies, replaying an idempotency key writes nothing new, and a
 * tampered entry breaks verification.
 */
@DataJpaTest
@Import({LedgerService.class, HashChainService.class})
class LedgerBalanceTest {

  @Autowired LedgerEntryRepository entries;
  @Autowired LedgerAccountRepository accounts;
  @Autowired LedgerService ledger;

  private UUID tenantId;
  private UUID cash;
  private UUID revenue;

  @BeforeEach
  void setUp() {
    tenantId = UUID.randomUUID();
    cash =
        accounts
            .save(new LedgerAccount(tenantId, "CASH", "Cash", LedgerAccount.Type.ASSET))
            .getId();
    revenue =
        accounts
            .save(new LedgerAccount(tenantId, "REVENUE", "Revenue", LedgerAccount.Type.REVENUE))
            .getId();
  }

  @Test
  void balancedPostingUpdatesBalances() {
    ledger.post(
        tenantId,
        List.of(LedgerService.Leg.debit(cash, 9900), LedgerService.Leg.credit(revenue, 9900)),
        "growth plan, Jan",
        "idem-1");
    assertEquals(9900, ledger.balanceCents(tenantId, cash));
    assertEquals(-9900, ledger.balanceCents(tenantId, revenue));
  }

  @Test
  void unbalancedPostingIsRejectedAndWritesNothing() {
    assertThrows(
        LedgerService.UnbalancedPostingException.class,
        () ->
            ledger.post(
                tenantId,
                List.of(
                    LedgerService.Leg.debit(cash, 9900), LedgerService.Leg.credit(revenue, 9800)),
                "off by a dollar",
                null));
    assertEquals(0, entries.count());
  }

  @Test
  void replayingIdempotencyKeyWritesNothingNew() {
    UUID first =
        ledger.post(
            tenantId,
            List.of(LedgerService.Leg.debit(cash, 2900), LedgerService.Leg.credit(revenue, 2900)),
            "starter plan",
            "idem-replay");
    UUID second =
        ledger.post(
            tenantId,
            List.of(LedgerService.Leg.debit(cash, 2900), LedgerService.Leg.credit(revenue, 2900)),
            "starter plan",
            "idem-replay");
    assertEquals(first, second);
    assertEquals(2, entries.count()); // one posting = two legs, not four
  }

  @Test
  void hashChainVerifiesAndDetectsTampering() {
    ledger.post(
        tenantId,
        List.of(LedgerService.Leg.debit(cash, 100), LedgerService.Leg.credit(revenue, 100)),
        "a",
        null);
    ledger.post(
        tenantId,
        List.of(LedgerService.Leg.debit(cash, 200), LedgerService.Leg.credit(revenue, 200)),
        "b",
        null);
    assertTrue(ledger.verifyChain(tenantId));
    // Tamper: rewrite one stored hash directly.
    LedgerEntry first = entries.findAllByTenantIdOrderByPostedAtAsc(tenantId).get(0);
    entries.save(
        new LedgerEntry(
            first.getId(),
            first.getPostedAt(),
            tenantId,
            first.getPostingId(),
            first.getAccountId(),
            first.getDebitCents(),
            first.getCreditCents(),
            first.getMemo(),
            first.getPreviousHash(),
            "00".repeat(32),
            first.getIdempotencyKey()));
    assertFalse(ledger.verifyChain(tenantId));
  }

  @Test
  void manyPostingsReconcileToTheCent() {
    long expected = 0;
    for (int i = 1; i <= 100; i++) {
      ledger.post(
          tenantId,
          List.of(
              LedgerService.Leg.debit(cash, i * 100L), LedgerService.Leg.credit(revenue, i * 100L)),
          "synthetic posting " + i,
          "idem-" + i);
      expected += i * 100L;
    }
    assertEquals(expected, ledger.balanceCents(tenantId, cash));
    assertEquals(-expected, ledger.balanceCents(tenantId, revenue));
    assertTrue(ledger.verifyChain(tenantId));
  }
}
