package com.centledger.service;

import static com.centledger.service.LedgerTemplate.Side.CREDIT;
import static com.centledger.service.LedgerTemplate.Side.DEBIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.service.LedgerTemplate.TemplateLeg;
import com.centledger.service.LedgerTemplate.UnbalancedTemplateException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Double-entry templates (ADR-0011): verification is symbolic — a template is proved to sum to zero
 * for every combination of input amounts, not just one test case — so a template that cannot
 * balance is rejected at definition time, never at posting time.
 *
 * <p>Pure unit tests, no Spring: the proof lives in the template itself, not in the database.
 */
class LedgerTemplateTest {

  private static final UUID CASH = UUID.randomUUID();
  private static final UUID REVENUE = UUID.randomUUID();

  @Test
  void nonZeroSumTemplateIsRejected() {
    // One amount appears only on the debit side: no input can ever balance it.
    assertThrows(
        UnbalancedTemplateException.class,
        () ->
            new LedgerTemplate(
                "broken",
                "debit with no matching credit",
                List.of(
                    new TemplateLeg("cash", DEBIT, "amount"),
                    new TemplateLeg("revenue", CREDIT, "other"))));
  }

  @Test
  void templateWithSameAmountTwiceOnOneSideIsRejected() {
    // Same amount debited twice, credited never: net coefficient +2.
    assertThrows(
        UnbalancedTemplateException.class,
        () ->
            new LedgerTemplate(
                "double_debit",
                "amount debited twice",
                List.of(
                    new TemplateLeg("cash", DEBIT, "amount"),
                    new TemplateLeg("revenue", DEBIT, "amount"))));
  }

  @Test
  void singleLegTemplateIsRejected() {
    assertThrows(
        UnbalancedTemplateException.class,
        () ->
            new LedgerTemplate(
                "single",
                "one leg cannot balance",
                List.of(new TemplateLeg("cash", DEBIT, "amount"))));
  }

  @Test
  void balancedTemplateVerifiesForAnyAmounts() {
    LedgerTemplate template = LedgerTemplates.PRORATION_CHANGE;
    template.verify(); // no throw: charge and credit each net to zero
    List<LedgerService.Leg> legs =
        template.expand(
            Map.of("charge", 3000L, "credit", 1500L), Map.of("cash", CASH, "revenue", REVENUE));
    long debits = legs.stream().mapToLong(LedgerService.Leg::debitCents).sum();
    long credits = legs.stream().mapToLong(LedgerService.Leg::creditCents).sum();
    assertEquals(4500, debits);
    assertEquals(debits, credits);
  }

  @Test
  void everyBuiltInTemplateIsVerifiedAtLoad() {
    assertTrue(LedgerTemplates.names().contains("subscription_charge"));
    assertTrue(LedgerTemplates.names().contains("proration_change"));
    for (String name : LedgerTemplates.names()) {
      LedgerTemplates.require(name).verify();
    }
  }

  @Test
  void unknownTemplateNameIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> LedgerTemplates.require("no_such_template"));
  }

  @Test
  void expandRejectsMissingAmountMissingAccountAndZeroAmount() {
    LedgerTemplate template = LedgerTemplates.SUBSCRIPTION_CHARGE;
    assertThrows(
        IllegalArgumentException.class,
        () -> template.expand(Map.of(), Map.of("cash", CASH, "revenue", REVENUE)));
    assertThrows(
        IllegalArgumentException.class,
        () -> template.expand(Map.of("amount", 9900L), Map.of("cash", CASH)));
    // A zero amount posts nothing: the caller must not post at all.
    assertThrows(
        IllegalArgumentException.class,
        () -> template.expand(Map.of("amount", 0L), Map.of("cash", CASH, "revenue", REVENUE)));
  }
}
