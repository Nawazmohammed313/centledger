# Event contracts (Kafka)

Topics are created by `config/KafkaConfig.java`. All events share one
envelope; consumers must be idempotent on `eventId`.

## Envelope

```json
{
  "eventId": "550e8400-e29b-41d4-a716-446655440000",
  "eventType": "subscription.created",
  "tenantId": "11111111-1111-1111-1111-111111111111",
  "occurredAt": "2026-12-09T23:00:00Z",
  "data": {}
}
```

- **Key:** `tenantId` — all events for one tenant go to the same
  partition, so per-tenant ordering is preserved.
- **Idempotency:** `eventId` is unique per event. A consumer that sees
  the same `eventId` twice must skip the second delivery.
- **Delivery:** at-least-once. Producers use `acks=all` and
  idempotent producers (`application.yml`).

## Topics

| Topic | Events | Producer |
|---|---|---|
| `centledger.subscription-events.v1` (3 partitions) | `subscription.created`, `subscription.plan_changed`, `subscription.canceled`, `subscription.payment_failed`, `subscription.recovered` | `BillingEventPublisher` |
| `centledger.ledger-postings.v1` (3 partitions) | `ledger.posting.created` — `data: {postingId, amountCents}` | `BillingEventPublisher` |
| `centledger.invoice-events.v1` (3 partitions) | `invoice.paid`, `invoice.payment_failed` | webhook handlers (via publisher) |
| `centledger.dlq.v1` (1 partition) | Failed events, with original payload + error | DLQ runbook (`docs/runbooks/dlq-replay.md`) |

## Schema rules

1. Topics are versioned in the name (`.v1`). A breaking change gets
   a new topic version; consumers support both during migration.
2. Amounts are integer cents (`amountCents`), never decimals.
3. `tenantId` is always present; an event without one is rejected.
4. No secrets, card data or full Stripe payloads on Kafka — ids and
   amounts only. Stripe payloads stay in the webhook handler.

## Schema evolution rules (ADR-0009)

- **Backwards-compatible changes** (add an optional field, add a new
  event `eventType`, widen an enum): allowed in place. Consumers
  ignore unknown fields and unknown `eventType` values (log and skip,
  never crash).
- **Breaking changes** (rename/remove a field, change a field's type
  or meaning, make an optional field required, change the record key):
  require a new topic version (`.v2`), a dual-publish period, and a
  consumer migration — the old topic is retired only after every
  consumer has moved.
- `eventId` semantics never change: it is the dedup key forever.
- **Schema registry is a future step, not a current one:** there is
  no registry in the local stack; these rules are enforced by code
  review and by the tests on the consumer side.

## Correlation propagation

Every event carries `eventId` and `correlationId`. The correlation id
is the same value as the HTTP `X-Correlation-Id` that triggered the
write (Stripe webhooks included — the webhook handler reads it from
the request, or one is generated): `CorrelationIdFilter` generates
one per request, the publisher stages it into the outbox row, the
relay stamps it onto the Kafka record headers, and consumers restore
it into MDC, so one id links the webhook, the outbox row, the Kafka
record, and the consumer's logs. The trace id is separate:
OpenTelemetry spans (`traceId`/`spanId` in the log pattern) cover the
in-process and Kafka-client hops.

## Where synchronous REST is the right choice (ADR-0009)

Events are used where fan-out adds value; the synchronous call is
kept where the caller needs the answer now:

| Flow | Choice | Why |
|---|---|---|
| Ledger posting validation + commit | **Sync REST** | A posting that fails validation must fail the caller's request — an async "maybe it posted" is a correctness bug |
| Stripe webhook claim | **Sync** | The event-id claim is the correctness boundary; a duplicate webhook must be answered `DUPLICATE_SKIPPED` now, not after a queue |
| Subscription changes | **Sync REST** | The caller needs the new state now; the event is fan-out |
| Billing events (subscription / ledger / invoice topics) | **Async via outbox** | Dunning, invoicing, dashboards, and the future ledger-agent consume independently without coupling to the write path |
| Drift detection | **Sync on demand** | A report the operator asks for now, against the caller-supplied Stripe snapshot |

The rule: if the caller needs to know whether it worked, it is
synchronous; if other systems need to know that it happened, it is
an event.
