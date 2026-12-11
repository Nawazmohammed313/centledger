# ADR-0011: Double-entry postings go through verified templates

Date: December 2026. Status: Accepted.

## Context

`LedgerService.post` already rejected unbalanced postings, but the
balance check lived at the posting call site: every new business flow
(charge, refund, proration, usage) had to remember to build balanced
legs, and a new flow could build a balanced-looking posting that was
wrong in a subtler way — debiting the wrong account, or using two
amounts that only balanced for one input. The question was how to make
"this posting balances" a property of the *definition* of the posting,
not of each call.

## Decision

Postings are made through **double-entry templates** (`LedgerTemplate`,
`LedgerTemplates`, `LedgerService.postWithTemplate`):

- A template is a named recipe: legs of (account role, side, amount
  name). It carries no money and no account ids — only roles and
  amount names — so one template serves every tenant; the caller
  resolves roles to that tenant's accounts and amount names to integer
  cents.
- Every template is **mathematically verified to sum to zero**: for
  each amount name, the signed coefficients (+1 debit, −1 credit)
  across legs must net to 0. If that holds, the expanded legs balance
  for *every* combination of input amounts, not just the amounts in
  one test. Verification runs in the template constructor, and the
  built-in registry verifies every template again at class-load time,
  so an unbalanced template fails the application at startup.
- The low-level `post(legs)` remains as the primitive — the template
  path and reversals both use it, and it re-checks the balance before
  writing. Defence in depth, not either/or.
- The `LedgerController` posting endpoint routes through the
  `two_leg_posting` template; business templates
  (`subscription_charge`, `subscription_refund`, `usage_charge`,
  `invoice_payment`, `proration_change`) are the API the next
  business flows use.

## Why this shape — the Adyen model

This is modelled on Adyen's published accounting design ("Design to
Duty: The Accounting and Reporting Systems at Adyen", 2021-08-23 —
see `docs/real-world-model.md`): at Adyen, the only way to add
records to the accounting system is via templates, and templates are
mathematically verified so every combination of input amounts nets to
0. We took the *pattern* — templates as the only posting recipe,
symbolic verification, fail-fast on a bad template — and wrote all
the code from scratch. Adyen's implementation is closed-source; no
code was copied, and there is no affiliation.

## Alternatives considered

- **Per-call balance checks only (status quo ante, rejected):** the
  check existed, but it proved nothing about the *recipe* — only
  about one posting's numbers. A template that can never balance
  (an amount debited but never credited) would pass every
  single-posting check until the day it didn't.
- **Numeric verification with sample amounts (rejected):** checking
  that a template balances for, say, $10.00 and $99.99 proves
  nothing about $0.01 or $10,000,000.01. Symbolic coefficient
  checking is both simpler and stronger.
- **Templates stored in the database with a runtime editor
  (rejected):** an operator-editable template is an unaudited way to
  change what money means. Templates are code, reviewed in a PR like
  any other money rule. If a template ever needs to change, the
  change is a commit with a test.
- **Single-entry postings for simple flows (rejected):** see
  ADR-0002. A template that posts one leg cannot be verified
  sum-to-zero by construction.

## Consequences

- A new posting type means a new template plus a test that the
  template verifies — the review question becomes "is this recipe
  right?" instead of "did this call site remember the check?".
- Template expansion rejects a zero amount: a $0 change posts
  nothing at all rather than a zero leg. Callers with a zero side
  (e.g. a proration with no charge) must not post, or must post a
  single-amount template.
- Amounts are still integer cents (`long`); templates never see a
  float. Currency is validated per posting as before.
- Not copied from Adyen: Adyen shards its accounting across several
  PostgreSQL clusters and runs inter-cluster transfers; this project
  is one database, one cluster. The template pattern transfers; the
  sharding does not apply at this scale and is not claimed.

## What still needs doing

- Route the invoice-paid flow through `invoice_payment` when the
  webhook marks an invoice PAID — gated on per-tenant account
  provisioning (the webhook must never fail because an account row
  is missing). Until then, templates cover manual postings and the
  controller path.
