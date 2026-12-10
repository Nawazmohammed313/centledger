# ADR-0007: Service map — API, ledger, invoice-parser; ledger extraction path

Date: December 2026. Status: Accepted.

## Context

centledger has two deployables (Java API + Python invoice-parser)
and one database, and a ledger module inside the API that looks like
it wants to be a third service. This ADR records the service map —
what is a service, what is a module, and why — and the migration path
for the ledger, so the map is a decision, not an accident.

## Decision — the service map

| # | Service (deployable) | Owns | Data | Scales with |
|---|---|---|---|---|
| 1 | `api` — centledger API | Subscriptions, plans, proration, dunning, usage, drift, webhooks, ledger postings | Postgres `centledger` (RLS, one schema) | Billing writes, webhook volume |
| 2 | `invoice-parser` | Invoice parsing + matching (deterministic, stateless) | None — stores nothing | Invoice-parse volume (CPU-bound) |
| 3 | `dashboard` | Read-only operator UI | None — calls the API + parser | Operator sessions |

Fleet size: **2 backend services + dashboard.** The ledger is a
module inside the API, not a service — see below.

### What is split now, and why: the parser (ADR-0004)

Already decided and implemented: different runtime (Python vs
Java), CPU-bound heuristic work, independent scaling, and failure
isolation (a parser crash must never take down billing). ADR-0008
adds the resilient client the API uses to call it.

### What stays in the API, and why: the ledger

The ledger stays inside the API because it is the money invariant,
and today it writes in the same Postgres transaction as the business
change it records (subscription change → posting; webhook → posting).
Splitting it now would turn every posting into a distributed
transaction or a saga with compensating reversals — the most
dangerous split in the system — for no scaling benefit: ledger
writes are 1:1 with billing writes, and ledger reads are served by
the same API.

### Ledger extraction path (migration, not done)

If ledger read/write volume diverges from billing (e.g. audit-heavy
reads, or a second writer of postings), the ledger leaves the API
via the outbox (ADR-0005's follow-up), not via a shared table:

1. The API stops writing `ledger_entries` / `ledger_entry_lines`
   directly; it publishes `ledger.posting.created` from the
   transactional outbox (the topic already exists).
2. A new `ledger-service` owns the ledger tables, the hash chain,
   the balance invariant, and the RLS policies on those tables,
   consuming `ledger.postings` idempotently (idempotency key =
   posting id, already unique per tenant).
3. The API reads balances via the ledger service's API; the ledger
   service never calls the API synchronously on its write path.
4. Until then, the ledger stays in the API — the split is a trigger
   and a mechanism, not a diagram.

### Data

- **One Postgres database for the API** (ADR-0006 still applies).
  The parser stores nothing (ADR-0004) — a second database for it
  would be a second system of record for parsed invoices, which is
  exactly what the stateless design avoids.
- **No cross-service database reads.** The API never reads parser
  state (there is none); the parser never touches Postgres. The
  parser learns ledger refs only because the API sends them in the
  `/match` request body.

### Communication

- **Synchronous (REST):** API → parser (`InvoiceParserClient`:
  connect 1 s, read 5 s, ≤2 retries on 5xx/I-O only, circuit
  breaker 5 failures / 30 s). Parse/match only — never on a billing
  write path. If the parser is down, invoice ingestion degrades;
  billing does not (ADR-0008).
- **Asynchronous (Kafka):** billing domain events
  (`centledger.subscription-events.v1`, `centledger.ledger-postings.v1`,
  `centledger.invoice-events.v1`, `centledger.dlq.v1`). At-least-once,
  idempotent consumers, tenant id as partition key. The outbox is
  still the documented gap (ADR-0005).
- **No API gateway is wired.** The dashboard calls the API and the
  parser directly (`NEXT_PUBLIC_API_BASE_URL`,
  `NEXT_PUBLIC_PARSER_BASE_URL`). A gateway is a documented future
  step, not a wired component. Service discovery is DNS
  (`http://invoice-parser:8000`, `invoice-parser:8000` in K8s).

### Deployment and operations (per service)

Each deployable has its own Dockerfile, Compose service, K8s
Deployment + Service, health/readiness endpoints, and Prometheus
scrape job. The parser now exposes `/health` (liveness),
`/health/ready` (readiness), and `/metrics` (Prometheus text
exposition, no new dependency). The API exposes Actuator health,
metrics, and Prometheus.

## Alternatives considered

- **Split the ledger now (rejected):** see above — it converts the
  money invariant into a saga with no scaling evidence.
- **Parse inside the Java API (rejected):** ADR-0004.
- **A second Postgres for the parser (rejected):** ADR-0006 — the
  parser is stateless by design.
- **Stay one service (rejected):** the parser split already exists
  and is justified; pretending the API is a monolith would hide a
  real boundary.

## Consequences

- The map fits on one page (`docs/service-map.md`); a hiring manager
  can see what is split, what is not, and what would change the answer.
- Billing writes never depend on the parser; the parser never
  depends on billing state except what it is sent per request.
- The ledger has a named exit route (outbox → ledger-service) that
  can be taken without a rewrite.
