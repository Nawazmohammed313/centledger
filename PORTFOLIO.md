# Portfolio — three billing systems, one story

These three projects were built in December 2026 as a single
portfolio set by a Senior Software Engineer (9+ years, Goldman
Sachs) whose background is event-driven billing and subscription
systems — 2.3M+ daily transactions, reconciliation and audit trails,
real-time dashboards, p99 latency work (450 ms → 300 ms). Each repo
is original code, synthetic data only, no client data, no copied
code. They are siblings, not forks of each other: each solves a
different slice of the same domain, and together they show the full
billing stack.

| Repo | What it is | The hard problem |
|---|---|---|
| **ledgerflow** | Event-driven billing / subscription platform with a reconciliation engine + Next.js dashboard | Reconciling 2.3M+ daily transactions across systems, to the cent |
| **meterflow** | Real-time usage metering | Ingesting high-volume usage events, aggregating them correctly, enforcing entitlements |
| **centledger** (this repo) | Multi-tenant Stripe SaaS billing ledger + invoice parsing | Idempotent webhooks, dunning, proration, tenant isolation, a hash-chained double-entry ledger |

## How they fit together

```
meterflow ──usage events──▶ centledger ──invoices──▶ ledgerflow
(meter it)                  (bill it, ledger it)      (reconcile it)
```

- **meterflow** answers: how much did this customer use, right now?
- **centledger** answers: what do they owe, did Stripe confirm it,
  does the ledger balance, and can we prove no entry was tampered with?
- **ledgerflow** answers: does what we billed match what every other
  system thinks happened?

A reviewer can read any one repo alone — each is complete and
runnable — or read all three as the arc: metering → billing →
reconciliation, which is exactly the arc of the author's Goldman
Sachs billing work.

## Honest scope

- All three are December 2026 portfolio projects. No production
  traffic, no customers, no revenue is claimed for any of them.
- Numbers in each repo are synthetic or locally measured load-test
  results, labelled as such in that repo's docs.
- Inspiration is credited where it applies (centledger credits Gopal
  Sabhadiya's publicly described SaaS billing work in its README);
  no affiliation is claimed, and no other project's numbers are
  presented as these projects' results.
