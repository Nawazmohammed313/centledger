# Reliability (centledger)

Decisions: ADR-0009. Runbooks: `docs/runbooks/dlq-replay.md`,
`docs/runbooks/incident.md`. Failure matrix:
`docs/failure-modes.md`. Chaos tests: `docs/chaos-tests.md`.

## Delivery guarantees

- **At-least-once everywhere, exactly-once by idempotent consumers.**
  The Stripe webhook claim (event id as PK), the ledger
  idempotency key, and the usage idempotency key are the three
  Postgres-backed guarantees; Redis is a fast-path cache for them.
  A Stripe redelivery returns `DUPLICATE_SKIPPED`; a Kafka
  redelivery is deduplicated on `eventId`.
- **Transactional outbox (ADR-0005, implemented Dec 2026):** the
  event row commits or rolls back with the business row.
  `OutboxRelay` publishes through `OutboxKafkaPublisher` — bounded
  retries (max 3, exponential backoff with full jitter —
  `RetryPolicies`) behind a Resilience4j circuit breaker; the
  fallback returns false, so the row waits instead of the relay
  dying. A crash between broker ack and marking the row published
  causes a redelivery, which is a no-op for consumers. Rows are
  never auto-deleted or auto-dead-lettered.
- **Retries:** only for transient failures, only on idempotent
  operations. Never retry a 4xx, never retry a non-idempotent write.
- **DLQ + replay:** failed webhooks stay `FAILED` with the error
  message; replay is a Stripe resend (the handler claims the event
  id; an already-processed resend is skipped as a duplicate) or a
  Kafka DLQ republish with the same `eventId`. Never re-charge a
  customer to fix a webhook. See `docs/runbooks/dlq-replay.md`.

## Timeouts (all in `application.yml`)

| Call | Timeout |
|---|---|
| Kafka producer delivery / request / max-block | 120 s / 30 s / 10 s |
| Kafka consumer max-poll-interval | 300 s |
| Redis | 2 s |
| Tomcat connection | 5 s |
| Invoice-parser client | See ADR-0008 (parser-client resilience) |

## Graceful shutdown

`server.shutdown=graceful`, `spring.lifecycle.timeout-per-shutdown-phase:
30s`, async executor waits 30 s, k8s `terminationGracePeriodSeconds:
45`. A webhook redelivery during a rollout is absorbed by the
event-id claim.

## Health / readiness

- Liveness: `/actuator/health/liveness` (process alive).
- Readiness: `/actuator/health/readiness` (DB, Redis, Kafka, plus
  outbox lag). `OutboxHealthIndicator` reports DOWN when the oldest
  unpublished row is older than 10 minutes or 1,000 rows are
  unpublished.

## Migrations

Flyway, `validate` mode. V2 creates the outbox table and the
hot-path indexes. Migrations are additive-only. RLS is not enabled
on `outbox_events` (the relay reads across tenants by design).

## Backups / PITR / failover (operational, not implemented here)

- **Backups:** the local stack has a single Postgres with a Docker
  volume and no backup job. Production needs nightly `pg_basebackup`
  (or the managed service's backup) plus WAL archiving for PITR, and
  a tested restore. The ledger's hash chain gives a tamper check on
  restore, but it is not a substitute for a backup.
- **PITR:** with WAL archiving, restore to any point in the retention
  window; the outbox relay then re-publishes any rows whose
  `published_at` is null after the restore point, which is safe
  because consumers deduplicate.
- **Failover:** Patroni-style (managed Postgres with automatic
  failover, or Patroni + etcd) is the documented target. The app
  already tolerates a Postgres outage the right way: readiness goes
  DOWN, the pod leaves rotation, webhook handling fails closed
  (Stripe retries), and the outbox holds events until the database
  returns. What is *not* built: a standby, a failover rehearsal, or
  a read replica.
- **Kafka:** single broker locally, replication factor 1. Production:
  3 brokers, replication factor 3, `min.insync.replicas=2`, and the
  outbox as the durability boundary while the broker is down.
- **Redis:** cache only. Losing Redis loses nothing durable; the
  Postgres unique constraints are the guarantees.
- **Stripe:** test mode only. No live keys are accepted by
  configuration validation (`StripeConfig`).
