# ADR-0012: The edge never writes the ledger's database — PAL-style local queue + forwarder

Date: December 2026. Status: Accepted. Supersedes the framing of
ADR-0005 (the outbox is no longer "the next step" — it is the
implemented edge/ledger split, and it is now wired into the ledger
itself).

## Context

ADR-0005 closed the dual-write gap: `BillingEventPublisher` stages
events into an `outbox_events` table in the same transaction as the
business write, and `OutboxRelay` publishes them to Kafka. But
nothing in the business code actually staged events — the publisher
had no callers, so the relay had nothing to forward and the pattern
was documentation, not behaviour. The ledger — the one place where an
event *must* exist for every state change — never published one.

## Decision

- **The ledger stages its own events.** `LedgerService.post` stages
  a `ledger.posting.created` event through `BillingEventPublisher`
  in the *same* transaction as the legs. A fresh posting therefore
  always has an outbox row; a replayed idempotency key stages
  nothing (the posting was not re-written, so no event is owed).
  Reversals stage an event too — a reversal is a posting.
- **The outbox is the only path from a write to Kafka.** No service
  sends to Kafka directly. The relay (`OutboxRelay`, `@Scheduled`,
  batch 100, `FOR UPDATE SKIP LOCKED`) is the only Kafka publisher,
  through `OutboxKafkaPublisher` (Resilience4j breaker + bounded
  retries). Delivery is at-least-once; consumers deduplicate on
  `eventId`.
- **The edge stays stateless and never writes a central database.**
  The API writes only its local PostgreSQL — the outbox table lives
  in the same database as the business rows, which is what makes the
  atomic commit possible. Kafka being down, or the relay being
  behind, never blocks a posting: the row waits in Postgres and
  publishes when Kafka returns. This is the availability split that
  matters: billing writes stay up when the event bus is down.

## Why this shape — the Adyen model

This is Adyen's Payments Acceptance Layer (PAL) pattern, as Adyen
describes it in "Design to Duty: How we make architecture decisions
at Adyen" (2021-07-28) and "Design to Duty: The Accounting and
Reporting Systems at Adyen" (2021-08-23) — see
`docs/real-world-model.md`:

- PAL is stateless; it validates, saves the payment in a **local
  PostgreSQL database**, returns 202, and a **separate process picks
  the row up** when possible. If accounting is down, the forwarder
  runs behind and PAL availability is unaffected; if PAL crashes, no
  payment is lost because the queue is in a database, not memory.
- Externally exposed systems are **prohibited from writing to
  central databases**.

We took the pattern — local queue table + forwarder, edge
availability decoupled from accounting availability, at-least-once
with consumer-side dedup — and implemented it with our own code
(Postgres outbox + scheduled relay). No Adyen code was copied (it is
closed-source) and there is no affiliation.

## What was deliberately NOT copied

- **Kafka exactly-once (rejected as a claim, again):** Adyen itself
  notes it used PostgreSQL + Java custom streaming instead of Kafka
  because exactly-once was not supported by Kafka at the time. Our
  position is unchanged from ADR-0005: Kafka's exactly-once applies
  to stream processing, not to a Postgres+Kafka dual write. What the
  outbox gives is *atomic staging* (the event row commits with the
  business row) plus at-least-once delivery; "exactly-once" is not
  claimed anywhere. The two places that used to say "exactly-once"
  loosely (`docs/branching.md`, `docs/chaos-tests.md`) now say
  at-least-once with idempotent consumers.
- **Adyen's scale mechanisms:** no sharded accounting clusters, no
  20x headroom design, no CockroachDB at the edge (our idempotency
  state lives in the same Postgres as everything else — see
  ADR-0013). Those solve Adyen's volume; they would be
  over-engineering here, and claiming them would be dishonest.
- **202-on-queueing for the API:** Adyen's PAL returns 202 after
  queueing. Our ledger posting is synchronous — the caller gets the
  posting id back in the same request, because the posting itself is
  the transaction. The async part is only the *fan-out* (Kafka), not
  the write. The 202 pattern applies to our webhook endpoint only in
  spirit: it answers 200 immediately and does the work in the same
  transaction.

## Alternatives considered

- **Direct Kafka send from the service (rejected):** the dual write
  ADR-0005 already rejected. A crash between commit and send loses
  an event with no trace.
- **CDC / Debezium (rejected for now):** change-data-capture would
  also close the gap, but it adds a connector, a schema registry
  question, and an operator surface for a problem a 100-line relay
  solves. Revisit if the relay becomes a bottleneck or if a second
  consumer needs raw row changes rather than domain events.
- **Outbox table in a separate database (rejected):** atomicity with
  the business row is the whole point. A separate outbox database
  reintroduces the dual-write window the outbox exists to close.

## Consequences

- Every ledger posting now produces exactly one outbox row (fresh
  postings) or zero (replays). Tests assert this
  (`LedgerBalanceTest.freshPostingStagesExactlyOneOutboxEvent`).
- The relay is a single point of delay, not of loss: a stuck relay
  shows up in the outbox-lag gauge, the `OutboxHealthIndicator`,
  and the `CentledgerOutboxLagHigh` alert — it cannot silently drop
  an event.
- Ordering is per tenant (tenant id is the Kafka key) and sequential
  within a relay run; throughput comes from batch size and poll
  interval, not concurrency.
- Outbox rows are never auto-deleted or auto-dead-lettered — skipping
  a failed row would reorder a tenant's events (see
  `docs/runbooks/dlq-replay.md`).
