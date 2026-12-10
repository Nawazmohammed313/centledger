# ADR-0009: Scalability, reliability, observability

Date: December 2026. Status: Accepted.

## Context

centledger v0.1 proved multi-tenant billing with RLS, a hash-chained
double-entry ledger, idempotent Stripe webhooks, dunning, and drift
detection — but with a documented gap: ADR-0005 deferred the
transactional outbox, leaving a dual-write window between Postgres
and Kafka. The rest of the scalability story was also missing: list
endpoints unbounded, no tracing, no alert rules, no horizontal-scaling
manifests, no failure tests. This ADR records the pass that closes
the outbox gap and adds the rest, without changing any business rule.
Related: ADR-0005 (outbox — see its Dec 2026 addendum), ADR-0007
(service map / ledger extraction), ADR-0008 (parser-client
resilience), ADR-0006 (Postgres/Redis/observability baseline).

## Decision

### The outbox gap is closed (ADR-0005 addendum)

- `BillingEventPublisher` no longer sends to Kafka. It stages the
  event row through `OutboxService` in the caller's transaction;
  `OutboxRelay` publishes staged rows (batch 100, poll 1 s,
  `FOR UPDATE SKIP LOCKED`) through `OutboxKafkaPublisher`
  (Resilience4j circuit breaker + bounded retries). A crash between
  the Postgres commit and the Kafka send can no longer lose an event.
- Delivery stays at-least-once; consumers deduplicate on `eventId`.
- RLS is deliberately *not* enabled on `outbox_events`: the relay
  reads across tenants by design, and the table holds ids and amounts
  only. Flyway V2 creates the table and the hot-path indexes.

### Stateless, horizontally scalable

- The API holds no in-memory state: ledger, outbox, and webhook
  claims live in Postgres; idempotency and balance caches live in
  Redis; auth is stateless JWT. Any replica can serve any request.
- `k8s/` (new): Deployment 2 replicas by default, HPA 2–6 on CPU 70%
  / memory 80%, PodDisruptionBudget `minAvailable: 1`,
  `terminationGracePeriodSeconds: 45` to match
  `server.shutdown=graceful`. The 2-replica default (rather than 3)
  is deliberate: the outbox relay and the webhook claim path are both
  safe with concurrent replicas, but the ledger hash chain is a
  single-writer logical structure and 2 replicas cover the API's
  read/write mix.
- Connection pooling: HikariCP max 20 / min-idle 5, connection timeout
  5 s, max lifetime 30 min, leak detection 30 s. Tomcat threads
  capped at 100, max connections 1,000.
- Kafka: topics stay at 3 partitions, keyed by tenant id (ordering
  per tenant, parallelism across tenants). Local replication factor
  is 1; production must run 3 brokers with replication factor 3 and
  `min.insync.replicas=2`. The relay publishes rows sequentially per
  run to preserve per-tenant ordering; throughput comes from batch
  size and poll interval, not parallel publish.

### Indexed queries, pagination

- Flyway V2 adds the hot-path indexes (`docs/scalability.md` has the
  index → query map): outbox unpublished; webhook events by
  (status, received_at); subscriptions by (tenant, status) and
  (tenant, created_at, id); ledger entries by
  (tenant, posted_at, id); invoices by (tenant, status, created_at);
  usage by (tenant, subscription, metric); dunning by
  (subscription, next_retry_at).
- List endpoints are bounded (max 100). The audit-trail reads use
  cursor pagination (`platform.CursorPage`: opaque
  `(posted_at, id)` / `(created_at, id)` keyset, limit+1 trick) —
  `GET /api/v1/ledger/entries/page`,
  `GET /api/v1/subscriptions/page`. Other lists take a bounded
  `limit` via `Pageable`.

### Caching (Redis, TTL + invalidation)

- Ledger balances are cached (`LedgerBalanceCache`, 30 s TTL, key
  scoped by tenant + account so one tenant's balance can never be
  served to another), with *eager* invalidation on every posting —
  a write is visible on the next read; the TTL is only a backstop.
- What is not cached: hash-chain verification (always reads the real
  rows) and the entry list itself (cursor-paginated from Postgres).
- Redis is a cache, never a source of truth: balance reads and the
  idempotency fast path (`IdempotencyService`) both fall back to
  Postgres on a Redis failure, logged, never fatal.

### Backpressure and bounded queues

- Outbox relay batch 100, Kafka consumer `max-poll-records: 50`,
  async executor bounded (`AsyncConfig`: core 4 / max 8, queue 100,
  `CallerRunsPolicy`).
- Stripe webhook handling is claim-first and synchronous by design
  (ADR-0003): the claim is the correctness boundary, and Stripe
  retries any non-2xx — the API must answer fast, so webhook work
  stays small and synchronous while fan-out goes through the outbox.

### Reliability

- At-least-once delivery + idempotent consumers (unchanged). The
  relay's publish path has bounded retries (max 3, exponential
  backoff with full jitter — `RetryPolicies`) behind a Resilience4j
  circuit breaker; the fallback returns false, so the row waits in
  the outbox instead of the relay dying on one failed publish.
  `OutboxEvent` records `attempts`/`last_error`; rows are never
  auto-deleted or auto-dead-lettered — reordering a tenant's events
  by skipping a failed one would be worse than waiting.
- Timeouts everywhere: Kafka producer delivery 120 s / request 30 s /
  max-block 10 s; Redis 2 s; Tomcat connection timeout 5 s.
  (Stripe client timeouts are the parser-client pass's — ADR-0008.)
- Graceful shutdown: `server.shutdown=graceful`, 30 s shutdown
  phase, executor waits 30 s. A webhook redelivery during a rollout
  is absorbed by the event-id claim.
- Health/readiness: liveness/readiness probes enabled. The
  `OutboxHealthIndicator` reports DOWN when the oldest unpublished
  row is older than 10 minutes or 1,000 rows are unpublished.
  `@EnableScheduling` was missing from the application class — the
  relay's `@Scheduled` method would never have run — and is added here.
- Backups / failover: single local Postgres; PITR and Patroni-style
  failover are documented in `docs/reliability.md` as operational
  requirements, not claimed as implemented.

### Observability

- Structured logfmt via `logback-spring.xml`: every line carries
  `correlationId` (`CorrelationIdFilter`, highest precedence, ahead
  of the security filter chain) plus `traceId`/`spanId` once tracing
  is on. The correlation id is copied into outbox event envelopes.
- OpenTelemetry tracing is wired (`micrometer-tracing-bridge-otel` +
  OTLP exporter, Jaeger all-in-one in docker-compose, 100% sampling
  locally / 10% in the k8s ConfigMap). The
  `micrometer-registry-prometheus` dependency was missing — the
  `/actuator/prometheus` endpoint could not have worked — and is added here.
- Metrics (`CentledgerMetrics`): webhook outcomes by Stripe event
  type (a bounded set) and outcome, outbox published/failed, and the
  two outbox gauges the alerts fire on. Tags are never a Stripe event
  id, tenant id, or subscription id.
- Alerts (`monitoring/alert-rules.yml`, new `centledger-reliability`
  group alongside the existing parser group): API down, outbox
  lag/age, 5xx rate > 1%, p99 > 300 ms, webhook failures. Each links
  to its runbook (`docs/alerts.md`).

### Sync vs async (event-driven where necessary)

| Flow | Choice | Why |
|---|---|---|
| Ledger posting validation + balance | Sync, one tx | Money correctness; a posting must balance *now* |
| Webhook claim + dispatch | Sync, one tx | Claim-first is the idempotency boundary; Stripe retries non-2xx |
| Subscription state changes | Sync, one tx | Caller needs the subscription, not an eventual promise |
| Billing event fan-out | Async, outbox → Kafka | Dunning, invoicing, dashboards must not block billing writes |
| Dunning transitions | Async via events + sync state | The transition is state; the notification is fan-out |
| Invoice parsing | Separate service, sync client with breaker (ADR-0008) | Parsing is CPU work, not a billing write |
| DLQ / drift replay | Manual, audited | Replay re-applies state; charging is Stripe's job |

## Consequences

- The API surface grows by additive endpoints only (`/entries/page`,
  `/subscriptions/page`, bounded `limit` params); existing clients
  are unaffected. The publisher's public API is unchanged — only its
  durability guarantee changed.
- The relay is now the only Kafka publisher for billing events.
- Operators get paging alerts instead of discovering a stuck relay
  by accident; the runbooks gain a chaos-test script
  (`scripts/chaos-test.sh`) that proves the failure behaviour.

## Gaps (honest, not deferred silently)

- HPA scales on CPU/memory only; outbox-lag-based scaling needs a
  Prometheus adapter for custom metrics.
- Kafka consumer lag has no exported metric or alert (there are no
  Kafka consumers in this service yet — publishing only).
- No read replicas; single broker locally; no multi-region story.
- Tracing is wired but sampling and the Jaeger backend are local-dev grade.
- The invoice-parser service's own scaling is its own pass; the API
  side (timeouts, breaker) is ADR-0008's.
