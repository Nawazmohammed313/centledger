# Reviewing this project

centledger is a portfolio project by a Senior Software Engineer with
9+ years of experience, including billing/subscription systems at
Goldman Sachs. It was built in December 2026. All data is synthetic;
there are no client names, no revenue claims and no production
traffic figures. What follows is what to look at, and what to ask
about.

## The problem it solves

A SaaS company needs a billing system of record it can trust: plans
and trials, prorated changes, failed-payment recovery, metered usage
— and a ledger that balances to the cent, with an audit trail nobody
can quietly edit, across many tenants, fed by Stripe webhooks that
arrive at-least-once. That is what centledger is.

## First 3 files to open

1. **`src/main/java/com/centledger/service/StripeWebhookService.java`**
   — the idempotency core: verify signature → claim the event id →
   dispatch. This is the file the whole project stands or falls on.
2. **`src/main/java/com/centledger/service/LedgerService.java`**
   — balanced postings, hash-chained audit trail, idempotent replay.
   Read it with `src/test/java/com/centledger/service/LedgerBalanceTest.java`.
3. **`docs/adr/0005-kafka-vs-sync-outbox.md`** — the most honest file
   in the repo: it names the dual-write gap in the current design and
   says what the fix is, instead of hiding it.

## Design decisions to probe

- **"Why claim the webhook event id before dispatching?"**
  (ADR-0003.) The answer is crash-safety: process-then-record
  double-applies on a crash between the two steps.
- **"Why is Redis not the idempotency store?"** (ADR-0003, ADR-0006.)
  A cache flush must never re-enable double-charging; Postgres
  unique constraints are the guarantee.
- **"What would you change first in production?"**
  (CHANGELOG roadmap.) The transactional outbox — a reviewer
  should be able to argue the trade-off, not just name the pattern.
- **"How do you know the ledger balances?"** (LedgerBalanceTest,
  `verifyChain`.) Tests, not adjectives: 100 synthetic postings
  reconciling to the cent, tampering detected by the hash chain.
- **"What happens when a webhook arrives out of order?"**
  (`handleSubscriptionChanged`, Stripe `created` guard.)

## 3 interview talking points

1. **Idempotency as a system property, not a flag.** The same idea
   (a unique key, claimed before work, checked on replay) is applied
   three times — Stripe event ids, ledger posting keys, usage event
   keys — with Postgres as the backstop in each case.
2. **Tenant isolation in depth.** Application-level `tenant_id`
   scoping *and* Postgres RLS, with a test that proves a cross-tenant
   lookup returns nothing even when the id is known.
3. **Honest engineering.** The repo labels what is measured vs what
   is a target, names its own dual-write gap, and does not claim CI
   or load results it has not run. That is a senior signal in itself.

## Run it (2 minutes)

```bash
docker compose up --build
./scripts/demo-curls.sh        # parser demo needs no auth
```

See `README.md` for the full walkthrough and sample output.
