# ADR-0005: Kafka for billing events; sync where correctness needs it; outbox as the next step

Date: December 2026. Status: Accepted (with a documented gap).

## Context

Billing needs both synchronous correctness (a posting must balance
now) and asynchronous fan-out (dunning, invoicing, dashboards need to
know a subscription changed). The question is where each belongs.

## Decision

- **Synchronous, in one Postgres transaction:** ledger postings,
  subscription state changes, webhook claiming. If it touches money
  or the webhook idempotency claim, it is synchronous.
- **Asynchronous, via Kafka:** domain-event fan-out
  (`BillingEventPublisher`, topics in `docs/event-contracts.md`).
  Consumers are idempotent; delivery is at-least-once.
- **The gap, stated plainly:** publishing today is a dual write
  (Postgres commit, then Kafka send). A crash between the two can
  lose an event. That is bounded — consumers are idempotent and the
  drift report catches a missed subscription change — but it is a
  real gap, and the fix is the transactional outbox (below), not
  pretending the gap does not exist.

## Alternatives considered

- **Everything synchronous (rejected):** a slow downstream (email,
  dashboard) would block billing writes and couple availability.
- **Polling the database for changes (rejected):** polling is simple
  but adds latency, load, and a "which rows changed" protocol that
  reinvents a log badly. Kafka is the log.
- **Transactional outbox now (deferred, not rejected):** the right
  end state — write the event row in the same transaction as the
  business change, relay it to Kafka. Deferred only because the
  claim-first webhook path and the ledger invariants came first;
  it is the first roadmap item in `CHANGELOG.md`.
- **Exactly-once Kafka (rejected as a claim):** Kafka's exactly-once
  applies to stream processing, not to a Postgres+Kafka dual write.
  Claiming it would be dishonest; at-least-once + idempotent
  consumers is the honest design.

## Consequences

- Event consumers must tolerate duplicates and out-of-order delivery
  (they do — idempotency keys and the Stripe `created` guard).
- The outbox is roadmap item #1; until it lands, a publish failure
  is logged and surfaced, never silently dropped.

## Addendum — Dec 2026 (ADR-0009): the outbox is implemented

The gap above is closed. `BillingEventPublisher` now stages events
into an `outbox_events` table in the same transaction as the business
write (Flyway V2), and `OutboxRelay` (`@Scheduled`, batch 100,
`FOR UPDATE SKIP LOCKED`) publishes them to Kafka through
`OutboxKafkaPublisher` (Resilience4j breaker, bounded retries with
full jitter). The envelope id is the outbox row's `eventId` column —
the publisher stages with `stageWithEventId`, so the id inside the
Kafka envelope is the same id consumers deduplicate on (it is not
the row's surrogate PK `id`, which is a separate UUID). A crash
between broker ack and marking the row published causes a redelivery
that consumers deduplicate on `eventId`. RLS is deliberately not
enabled on `outbox_events` — the relay reads across tenants by
design; rows carry ids and amounts only, no Stripe payloads. The
dual-write failure mode (lost event on a crash between commit and
send) no longer exists; the remaining failure mode is a stuck relay,
which is visible in the outbox-lag gauge, the
`OutboxHealthIndicator`, and the `CentledgerOutboxLagHigh` alert —
see `docs/reliability.md` and `docs/alerts.md`.
