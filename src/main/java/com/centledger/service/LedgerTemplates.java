package com.centledger.service;

import static com.centledger.service.LedgerTemplate.Side.CREDIT;
import static com.centledger.service.LedgerTemplate.Side.DEBIT;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The built-in double-entry templates (ADR-0011).
 *
 * <p>Every template here is verified at class-load time: the static initializer calls {@link
 * LedgerTemplate#verify()} on each one, so a bad template fails the application at startup — the
 * same "verified automatically on every template change" property Adyen describes for its
 * accounting templates. Add a template by adding one entry here; there is no database table for
 * templates (they are code, reviewed in a PR like any other money rule) and no runtime template
 * editor (an operator-editable template would be an unaudited way to change what money means).
 *
 * <p>Account roles are deliberately generic — {@code cash}, {@code revenue}, {@code receivable} —
 * and resolved to a tenant's real accounts by the caller. A template never names an account id, so
 * one template serves every tenant.
 */
public final class LedgerTemplates {

  private LedgerTemplates() {}

  /** A manual two-leg posting: debit one account, credit another, same amount. */
  public static final LedgerTemplate TWO_LEG_POSTING =
      new LedgerTemplate(
          "two_leg_posting",
          "Manual posting: debit <debitAccount> and credit <creditAccount> by <amount>.",
          List.of(
              new LedgerTemplate.TemplateLeg("debitAccount", DEBIT, "amount"),
              new LedgerTemplate.TemplateLeg("creditAccount", CREDIT, "amount")));

  /** A subscription charge is recognised: cash (or receivable) in, revenue earned. */
  public static final LedgerTemplate SUBSCRIPTION_CHARGE =
      new LedgerTemplate(
          "subscription_charge",
          "Recognise a subscription charge: debit cash, credit revenue by <amount>.",
          List.of(
              new LedgerTemplate.TemplateLeg("cash", DEBIT, "amount"),
              new LedgerTemplate.TemplateLeg("revenue", CREDIT, "amount")));

  /** A refund reverses a charge: revenue back, cash out. */
  public static final LedgerTemplate SUBSCRIPTION_REFUND =
      new LedgerTemplate(
          "subscription_refund",
          "Refund a subscription charge: debit revenue, credit cash by <amount>.",
          List.of(
              new LedgerTemplate.TemplateLeg("revenue", DEBIT, "amount"),
              new LedgerTemplate.TemplateLeg("cash", CREDIT, "amount")));

  /** Metered usage billed on account: receivable up, revenue earned. */
  public static final LedgerTemplate USAGE_CHARGE =
      new LedgerTemplate(
          "usage_charge",
          "Bill metered usage: debit accounts receivable, credit revenue by <amount>.",
          List.of(
              new LedgerTemplate.TemplateLeg("receivable", DEBIT, "amount"),
              new LedgerTemplate.TemplateLeg("revenue", CREDIT, "amount")));

  /** An invoice is paid: the receivable clears into cash. */
  public static final LedgerTemplate INVOICE_PAYMENT =
      new LedgerTemplate(
          "invoice_payment",
          "Settle an invoice: debit cash, credit accounts receivable by <amount>.",
          List.of(
              new LedgerTemplate.TemplateLeg("cash", DEBIT, "amount"),
              new LedgerTemplate.TemplateLeg("receivable", CREDIT, "amount")));

  /**
   * A mid-cycle plan change: a new-plan charge and an old-plan credit, each balanced on its own
   * amount. Either side may be absent in the business sense, but the template itself always posts
   * both — the caller posts nothing at all when both amounts are zero, and posts a single-amount
   * template (charge or refund) when only one side is non-zero.
   */
  public static final LedgerTemplate PRORATION_CHANGE =
      new LedgerTemplate(
          "proration_change",
          "Prorated plan change: debit cash / credit revenue by <charge>, "
              + "and debit revenue / credit cash by <credit>.",
          List.of(
              new LedgerTemplate.TemplateLeg("cash", DEBIT, "charge"),
              new LedgerTemplate.TemplateLeg("revenue", CREDIT, "charge"),
              new LedgerTemplate.TemplateLeg("revenue", DEBIT, "credit"),
              new LedgerTemplate.TemplateLeg("cash", CREDIT, "credit")));

  private static final Map<String, LedgerTemplate> ALL;

  static {
    Map<String, LedgerTemplate> all = new LinkedHashMap<>();
    for (LedgerTemplate template :
        List.of(
            TWO_LEG_POSTING,
            SUBSCRIPTION_CHARGE,
            SUBSCRIPTION_REFUND,
            USAGE_CHARGE,
            INVOICE_PAYMENT,
            PRORATION_CHANGE)) {
      // Fail fast at startup if any built-in template is unbalanced.
      template.verify();
      all.put(template.name(), template);
    }
    ALL = Map.copyOf(all);
  }

  public static LedgerTemplate require(String name) {
    LedgerTemplate template = ALL.get(name);
    if (template == null) {
      throw new IllegalArgumentException("unknown ledger template: " + name);
    }
    return template;
  }

  public static Set<String> names() {
    return ALL.keySet();
  }
}
