# Scalability (centledger)

Decisions: ADR-0009. Load-test method: `docs/load-test-notes.md`
(targets only — no Java API benchmark has been run yet; the Python
invoice-parser measurement is the only measured number, in
`docs/load-test-results.md`).

## Stateless services, horizontal scaling

The API holds no in-memory state. Ledger, outbox, and webhook claims
live in Postgres; idempotency and balance caches live in Redis; auth
is stateless JWT. Any replica can serve any request. Kubernetes:
Deployment 2 replicas by default, HPA 2–6 on CPU 70% / memory 80%
(`k8s/`), PodDisruptionBudget `minAvailable: 1`. The 2-replica
default (rather than 3) is deliberate: the outbox relay and the
webhook claim path are both safe with concurrent replicas, but the
ledger hash chain is a single-writer logical structure and 2 replicas
cover the API's read/write mix.

## Connection pooling

HikariCP: max 20, min-idle 5, connection timeout 5 s, max lifetime
30 min, leak detection 30 s. Tomcat: threads max 100, min-spare 10,
max connections 1,000, connection timeout 5 s.

## Indexes (Flyway V2) — the hot paths never full-scan

| Index | Query it serves |
|---|---|
| `outbox_events (created_at) WHERE published_at IS NULL` | Relay claim query |
| `outbox_events (tenant_id, created_at)` | Per-tenant outbox inspection |
| `webhook_events (status, received_at)` | Failed-webhook triage |
| `subscriptions (tenant_id, status)` | Tenant subscription lists by status |
| `subscriptions (tenant_id, created_at, id)` | Cursor-paginated subscription list |
| `ledger_entries (tenant_id, posted_at, id)` | Cursor-paginated ledger audit trail |
| `invoices (tenant_id, status, created_at)` | Invoice lists by status |
| `usage_records (tenant_id, subscription_id, metric)` | Usage totals |
| `dunning_attempts (subscription_id, next_retry_at)` | Dunning retries due |

RLS is the second line of defence on every tenant-scoped table
(ADR-0001); the indexes serve the queries, RLS serves the isolation.

## Pagination

- Audit-trail reads use cursor pagination (`platform.CursorPage`):
  opaque `(posted_at, id)` / `(created_at, id)` keyset, limit+1
  trick, page size capped at 100.
  `GET /api/v1/ledger/entries/page`,
  `GET /api/v1/subscriptions/page`. A malformed cursor is a 400.
- Other lists take a bounded `limit` (default 100, max 100) via a
  `Pageable` repository query.

## Caching (Redis)

| Cached | TTL | Invalidation | Never cached |
|---|---|---|---|
| Ledger balance (per tenant + account) | 30 s | Eager on every posting + TTL backstop | Hash-chain verification, entry list |

The balance cache key is scoped by tenant and account, so one
tenant's balance can never be served to another. A write is visible
on the next read because posting invalidates both legs' keys.
Redis failures fail open to Postgres, logged. The idempotency
fast path (`IdempotencyService`, 7-day TTL) is the same pattern:
Postgres unique constraints are the guarantee, Redis is the cache.

## Kafka partitioning

Billing topics have 3 partitions, keyed by tenant id: ordering per
tenant, parallelism across tenants. The relay publishes rows
sequentially per run to preserve per-tenant ordering; throughput
comes from batch size (100) and poll interval (1 s), not parallel
publish. Local replication factor is 1; production must run 3
brokers with replication factor 3 and `min.insync.replicas=2`.
Producer: idempotence on, `acks=all`, delivery timeout 120 s.

## Backpressure / bounded queues

- Outbox relay: batch 100, `FOR UPDATE SKIP LOCKED` (two relay
  replicas never claim the same row).
- Kafka consumer `max-poll-records: 50` (no consumers in this service
  yet — publishing only; the setting is ready for the first consumer).
- Async executor (`AsyncConfig`): core 4 / max 8, queue 100,
  `CallerRunsPolicy`.
- Stripe webhook handling stays synchronous and small by design
  (ADR-0003): the claim is the correctness boundary, and Stripe
  retries any non-2xx — the API must answer fast, so webhook work
  stays in the request while fan-out goes through the outbox.

## Async vs sync

Sync where correctness needs it (ledger posting, webhook claim,
subscription changes); async where fan-out adds value (billing
events via the outbox). The full table is in ADR-0009.

## What would scale next (not done here)

- HPA on outbox lag needs a Prometheus adapter for custom metrics.
- Read replicas for the ledger audit-trail reads.
- More partitions only after measuring relay throughput — 3 is a
  starting point, and per-tenant ordering constrains parallelism
  more than partition count does.
- The invoice-parser service's own scaling is its own pass (the API
  side — timeouts, breaker — is ADR-0008's).
