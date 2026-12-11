# Chaos tests (centledger)

Script: `scripts/chaos-test.sh [all|kafka|redis|postgres]`.
Local docker compose stack only — never run against a shared
environment. The script stops a dependency, asserts the documented
behaviour, then restores the stack (a `trap` restores on exit, even
on failure).

## Scenarios

### 1. Kafka down (webhooks keep working, events wait in the outbox)

- Stop `kafka`. Webhook signature verification must still reject
  bad signatures with 400 — the verification path does not depend
  on the broker.
- Restart `kafka`. The outbox must drain to 0 unpublished rows.
- Proves: the outbox (ADR-0005) is the durability boundary.

### 2. Redis down (fail open for caches)

- Stop `redis`. Health must stay UP — Redis is a cache, and
  idempotency falls back to Postgres claims while balance reads
  compute directly.
- Restart `redis`. Stack recovers with no action.
- Proves: Redis is a cache, never a source of truth.

### 3. Postgres down (fail closed)

- Stop `postgres`. Readiness (`/actuator/health/readiness`) must
  report DOWN — the pod leaves rotation. Webhook handling fails
  closed; Stripe retries the delivery, so nothing is lost.
- Restart `postgres`. The app recovers; the outbox drains.
- Proves: fail-closed money handling and readiness semantics.

## Not automated (manual, documented)

- **Stripe webhook redelivery during a rollout:** restart the API
  mid-delivery and confirm the redelivery returns
  `DUPLICATE_SKIPPED` (event-id claim) with no double posting.
  Steps are in `docs/runbooks/dlq-replay.md`.
- **Outbox relay killed mid-batch:** stop the API while the outbox
  has unpublished rows, restart it, and confirm every row publishes
  (at-least-once; consumers deduplicate on `eventId`, so a redelivery
  after a crash between broker ack and marking the row published is
  expected, not a bug).
- **Drift after a missed event:** the drift report
  (`POST /api/v1/billing/drift`) is the detector for a subscription
  whose local state disagrees with Stripe; run it after any
  incident and confirm zero drift.

## Status

Not yet run in this environment (no Docker here to run the stack).
The script is written and syntax-checked (`bash -n`); the first run
and its results belong in `docs/load-test-results.md` next to the
load-test numbers, with the date and hardware recorded.
