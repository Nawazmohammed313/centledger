package com.centledger.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A double-entry posting template (ADR-0011).
 *
 * <p>Modelled on Adyen's accounting templates, as described in Adyen's own post "Design to Duty:
 * The Accounting and Reporting Systems at Adyen" (2021-08-23): the only way to add records to the
 * accounting system is via a template — a recipe of amounts and accounts — and every template is
 * mathematically verified to net to zero. This class is original code written for centledger; no
 * Adyen code was copied (Adyen's implementation is closed-source) and there is no affiliation.
 *
 * <p>A template is a list of legs. Each leg names an <em>account role</em> (resolved to a real
 * account id by the caller), a side (debit or credit), and an <em>amount name</em> (resolved to
 * integer cents by the caller). Verification is symbolic, not numeric: for each amount name, the
 * signed coefficients across legs (+1 for a debit leg, −1 for a credit leg) must sum to 0. If that
 * holds, the expanded legs balance for <em>every</em> combination of input amounts — not just the
 * amounts in one test — which is the property Adyen's verification proves. A template that fails
 * verification cannot be constructed: {@link #verify()} runs in the constructor, and the built-in
 * registry ({@link LedgerTemplates}) verifies every template again at class-load time, so an
 * unbalanced template fails the application at startup, not at the first posting.
 *
 * <p>Templates carry no money and no account ids themselves — only roles and amount names — so a
 * template is safe to share across tenants: tenant isolation is enforced when the caller resolves
 * roles to that tenant's accounts (see {@link LedgerService#postWithTemplate}).
 */
public final class LedgerTemplate {

  public enum Side {
    DEBIT,
    CREDIT
  }

  /**
   * One leg of a template: the account <em>role</em> to debit or credit, and the named amount that
   * funds it. The amount is a name, not a value — the same template posts $9.90 and $9,900 with the
   * same proof.
   */
  public record TemplateLeg(String accountRole, Side side, String amountName) {
    public TemplateLeg {
      Objects.requireNonNull(accountRole, "accountRole");
      Objects.requireNonNull(side, "side");
      Objects.requireNonNull(amountName, "amountName");
      if (accountRole.isBlank() || amountName.isBlank()) {
        throw new IllegalArgumentException(
            "template leg needs a non-blank account role and amount");
      }
    }
  }

  private final String name;
  private final String description;
  private final List<TemplateLeg> legs;

  public LedgerTemplate(String name, String description, List<TemplateLeg> legs) {
    this.name = Objects.requireNonNull(name, "name");
    this.description = Objects.requireNonNull(description, "description");
    Objects.requireNonNull(legs, "legs");
    this.legs = List.copyOf(legs);
    verify();
  }

  public String name() {
    return name;
  }

  public String description() {
    return description;
  }

  public List<TemplateLeg> legs() {
    return legs;
  }

  /**
   * Proves the template sums to zero for every combination of input amounts. For each amount name,
   * the signed coefficients (+1 debit, −1 credit) must net to 0; a template with a single leg, or
   * with an amount that appears only on one side, is rejected. Throws {@link
   * UnbalancedTemplateException} on the first violation, naming the amount.
   */
  public void verify() {
    if (legs.size() < 2) {
      throw new UnbalancedTemplateException(
          "template '" + name + "' needs at least two legs, has " + legs.size());
    }
    Map<String, Integer> net = new HashMap<>();
    for (TemplateLeg leg : legs) {
      int coefficient = leg.side() == Side.DEBIT ? 1 : -1;
      net.merge(leg.amountName(), coefficient, Integer::sum);
    }
    for (Map.Entry<String, Integer> entry : net.entrySet()) {
      if (entry.getValue() != 0) {
        throw new UnbalancedTemplateException(
            "template '"
                + name
                + "' does not sum to zero for amount '"
                + entry.getKey()
                + "' (net coefficient "
                + entry.getValue()
                + ": debits must equal credits for every input)");
      }
    }
  }

  /**
   * Expands the template into concrete legs. Every amount name used by the template must be present
   * in {@code amountsCents} and strictly positive — a zero amount posts nothing, so the caller
   * should not post at all instead of posting a zero leg — and every account role must be present
   * in {@code accountsByRole}. Amounts are integer cents; no floating point is involved.
   */
  public List<LedgerService.Leg> expand(
      Map<String, Long> amountsCents, Map<String, UUID> accountsByRole) {
    Objects.requireNonNull(amountsCents, "amountsCents");
    Objects.requireNonNull(accountsByRole, "accountsByRole");
    List<LedgerService.Leg> expanded = new ArrayList<>(legs.size());
    for (TemplateLeg leg : legs) {
      Long amount = amountsCents.get(leg.amountName());
      if (amount == null) {
        throw new IllegalArgumentException(
            "template '" + name + "' needs amount '" + leg.amountName() + "'");
      }
      if (amount <= 0) {
        throw new IllegalArgumentException(
            "template '" + name + "' amount '" + leg.amountName() + "' must be > 0, was " + amount);
      }
      UUID accountId = accountsByRole.get(leg.accountRole());
      if (accountId == null) {
        throw new IllegalArgumentException(
            "template '" + name + "' needs account for role '" + leg.accountRole() + "'");
      }
      expanded.add(
          leg.side() == Side.DEBIT
              ? LedgerService.Leg.debit(accountId, amount)
              : LedgerService.Leg.credit(accountId, amount));
    }
    return List.copyOf(expanded);
  }

  /** A template that cannot be proved to sum to zero. Not a posting error — a definition error. */
  public static class UnbalancedTemplateException extends IllegalArgumentException {
    public UnbalancedTemplateException(String message) {
      super(message);
    }
  }
}
