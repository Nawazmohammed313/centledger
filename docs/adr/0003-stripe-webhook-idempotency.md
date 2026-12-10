# ADR-0003: Stripe webhook handling — verify, claim, then dispatch

Date: December 2026. Status: Accepted.

## Context

Stripe delivers webhooks at-least-once: retries, duplicates and
out-of-order delivery are normal, not edge cases. A webhook handler
that double-applies a payment double-charges the ledger.

## Decision

Order of operations in `StripeWebhookService.handle` (do not reorder):

1. Verify the HMAC signature with the endpoint secret. Reject
   unverified payloads before parsing or storing anything.
2. Claim the event id: insert a `webhook_events` row keyed by the
   Stripe event id (primary key). If it already exists, return
   `DUPLICATE_SKIPPED` and do nothing else.
3. Dispatch by event type. Handlers are themselves idempotent
   (paid-invoice check, lookup-by-Stripe-id updates).
4. Out-of-order guard: a subscription update is ignored if its Stripe
   `created` timestamp is older than the last applied update.
5. Failures leave the row `FAILED` with the error message, for the
   DLQ replay runbook — never a silent retry that re-charges.

Redis (`IdempotencyService`) is a fast-path cache only; Postgres
unique constraints are the guarantee.

## Alternatives considered

- **Process-then-record (rejected):** a crash between processing and
  recording replays the event and double-applies it. Claim-first is
  the whole point.
- **Redis-only idempotency (rejected):** a flushed or failed Redis
  loses the record and duplicates return. Redis may be down; the
  Postgres check must still work.
- **Returning non-2xx for duplicates (rejected):** Stripe retries
  non-2xx, so a duplicate would be retried forever. Duplicates get
  200 with `DUPLICATE_SKIPPED`.
- **Trusting the payload without signature verification (rejected):**
  anyone could forge a "payment succeeded" event. Not negotiable.

## Consequences

- The claim insert and the dispatch share one transaction; a handler
  failure rolls the claim back to `FAILED` with the error recorded.
- Unknown event types are recorded, not failed — Stripe adds types
  over time and the system should not break on them.
