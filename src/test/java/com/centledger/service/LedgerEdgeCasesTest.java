package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.model.LedgerAccount;
import com.centledger.repository.LedgerAccountRepository;
import com.centledger.repository.LedgerEntryRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** Ledger edges: leg validation, multi-currency postings, reversals, empty tenant. */
@DataJpaTest
@Import({
  LedgerService.class,
  HashChainService.class,
  BillingEventPublisher.class,
  OutboxService.class,
  LedgerEdgeCasesTest.TestConfig.class
})
class LedgerEdgeCasesTest {

  /** ObjectMapper for BillingEventPublisher: the @DataJpaTest slice does not provide one. */
  @TestConfiguration
  static class TestConfig {
    @Bean
    ObjectMapper objectMapper() {
      return new ObjectMapper();
    }
  }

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
  void legRejectsNegativeAmounts() {
    assertThrows(IllegalArgumentException.class, () -> LedgerService.Leg.debit(cash, -100));
    assertThrows(IllegalArgumentException.class, () -> LedgerService.Leg.credit(revenue, -100));
  }

  @Test
  void legRejectsBothSidesAndZeroLeg() {
    assertThrows(IllegalArgumentException.class, () -> new LedgerService.Leg(cash, 100, 100));
    assertThrows(IllegalArgumentException.class, () -> new LedgerService.Leg(cash, 0, 0));
  }

  @Test
  void eurPostingVerifiesChain() {
    ledger.post(
        tenantId,
        List.of(LedgerService.Leg.debit(cash, 9900), LedgerService.Leg.credit(revenue, 9900)),
        "growth plan, Jan",
        "idem-eur-1",
        "EUR");
    assertEquals("EUR", entries.findAllByTenantIdOrderByPostedAtAsc(tenantId).get(0).getCurrency());
    assertTrue(ledger.verifyChain(tenantId));
    assertEquals(9900, ledger.balanceCents(tenantId, cash));
  }

  @Test
  void invalidCurrencyIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ledger.post(
                tenantId,
                List.of(LedgerService.Leg.debit(cash, 100), LedgerService.Leg.credit(revenue, 100)),
                "x",
                "idem-bad-ccy",
                "US"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ledger.post(
                tenantId,
                List.of(LedgerService.Leg.debit(cash, 100), LedgerService.Leg.credit(revenue, 100)),
                "x",
                "idem-bad-ccy2",
                "usd"));
  }

  @Test
  void reversalNetsBalancesToZeroAndChainStillVerifies() {
    UUID posting =
        ledger.post(
            tenantId,
            List.of(LedgerService.Leg.debit(cash, 9900), LedgerService.Leg.credit(revenue, 9900)),
            "growth plan",
            "idem-orig");
    ledger.postReversal(tenantId, posting, "refund for growth plan", "idem-reversal");
    assertEquals(0, ledger.balanceCents(tenantId, cash));
    assertEquals(0, ledger.balanceCents(tenantId, revenue));
    assertEquals(4, entries.count()); // original 2 legs + reversal 2 legs
    assertTrue(ledger.verifyChain(tenantId));
  }

  @Test
  void reversalOfUnknownPostingThrows() {
    assertThrows(
        IllegalArgumentException.class,
        () -> ledger.postReversal(tenantId, UUID.randomUUID(), "refund", "idem-nope"));
  }

  @Test
  void emptyTenantChainVerifiesAndBalanceIsZero() {
    assertTrue(ledger.verifyChain(UUID.randomUUID()));
    assertEquals(0, ledger.balanceCents(tenantId, cash));
  }

  @Test
  void zeroAmountPostingIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ledger.post(
                tenantId,
                List.of(LedgerService.Leg.debit(cash, 0), LedgerService.Leg.credit(revenue, 0)),
                "zero",
                "idem-zero"));
  }
}
