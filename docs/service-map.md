# Service map — centledger

How centledger is deployed, who owns what, and how the services talk.
The decisions behind this map are ADR-0004 (parser boundary),
ADR-0006 (one Postgres, Redis as cache), ADR-0007 (service map +
ledger extraction path), and ADR-0008 (parser client resilience).

## Deployables

| Service | Dir / image | Port | Tech | Own data | Health | Metrics job |
|---|---|---|---|---|---|---|
| `api` | `src/` | 8080 | Java 21 / Spring Boot 3 | Postgres `centledger` (RLS, Flyway) | `/actuator/health` | `centledger-api` |
| `invoice-parser` | `invoice-parser/` | 8000 | Python 3.12 / FastAPI | None — stateless, stores nothing | `/health`, `/health/ready` | `centledger-parser` (`/metrics`) |
| `dashboard` | `frontend/` | 3000 (mapped 3001) | Next.js 14 | None — calls API + parser | Next.js built-in | — |
| `postgres` | Compose only | 5432 | Postgres 16 (RLS) | `centledger` | `pg_isready` | — |
| `redis` | Compose only | 6379 | Redis 7 | Idempotency cache (not source of truth) | `PING` | — |
| `kafka` | Compose only | 9092 | Kafka 3.7 | Billing domain events | topic list | — |
| `prometheus` / `grafana` | `monitoring/` | 9090 / 3000 | Prometheus / Grafana | Scraped metrics | — | — |

**Fleet size: 2 backend services + dashboard.** The ledger is a
module inside the API, not a service — see "Ledger extraction path".

## Ownership (module → service)

| Module | Service | Notes |
|---|---|---|
| Subscriptions, proration, dunning, usage, drift | `api` | Business rules; synchronous where money is involved |
| Ledger (double-entry, hash chain) | `api` (module) | Money invariant; stays put — extraction path below |
| Stripe webhooks | `api` | Signature verify → claim event id → dispatch |
| Invoice parsing + matching | `invoice-parser` | Deterministic, stateless, CPU-bound (ADR-0004) |
| Billing events (Kafka) | `api` (`BillingEventPublisher`) | At-least-once; outbox is the documented gap (ADR-0005) |

## Communication

```
SaaS tenant ──HTTPS + JWT──▶ api:8080 ──REST──▶ invoice-parser:8000
Stripe (test) ──signed webhook──▶ api:8080   (parse/text, parse/csv, /match)
dashboard ──REST──▶ api:8080 · ──REST──▶ invoice-parser:8000 (direct)
api ──JDBC (RLS)──▶ postgres:5432/centledger · ──Redis──▶ redis:6379
api ──Kafka──▶ centledger.*.v1 topics (subscription, ledger, invoice, dlq)
```

- **Synchronous (REST):** API → parser only, via
  `InvoiceParserClient` (connect 1 s, read 5 s, ≤2 retries on
  5xx/I-O only, breaker 5 failures / 30 s, 503 when down).
  Dashboard → parser directly for the review-queue UI.
- **Asynchronous (Kafka):** billing domain events; tenant id is the
  partition key; consumers idempotent on `eventId`.
- **No gateway, no service mesh.** The dashboard calls both services
  directly; services address each other by DNS name
  (`invoice-parser:8000`). A gateway is a documented future step,
  not a wired component.
- **No cross-service database reads.** The parser never touches
  Postgres; the API sends it ledger refs per request.

## Scaling

| Service | Scale by | How |
|---|---|---|
| `api` | Billing writes, webhook volume | Replicas; webhook claiming is idempotent, so concurrent delivery is safe |
| `invoice-parser` | Parse volume (CPU-bound) | Replicas freely — stateless, no shared state, no coordination |

## Failure modes across the boundary

| Failure | Behaviour |
|---|---|
| Parser down | API parse/match endpoints return 503; billing writes, webhooks, and ledger continue normally; dashboard parser page shows "unreachable" |
| Parser slow | Client read timeout (5 s) trips; breaker opens after 5 failures; no billing thread is held |
| Parser returns 413 | Oversize input rejected at both ends; caller error, never retried |
| Kafka down | Event fan-out pauses; billing writes continue (dual-write gap, ADR-0005) |
| Postgres down | API down; parser keeps answering (it holds no state) — but with no ledger refs to match against |
| Redis down | Idempotency falls back to Postgres unique constraints (ADR-0006) |

## Ledger extraction path (migration, not done)

See ADR-0007: outbox → `ledger-service` owning `ledger_entries` /
`ledger_entry_lines`, the hash chain, and the balance invariant.
Trigger: ledger read/write volume diverging from billing, or a
second writer of postings. Until then the ledger stays in the API.

## ledger-agent (queued, not built)

See ledgerflow's ADR-0012 (the canonical note for the portfolio):
the agent will be a separate service, a client of these APIs, with a
tool-calling boundary and a human approval gate on every acting tool.
It is not in this repo and not in this map as a deployable.
