# ADR-0013: DB-backed idempotency records with saved-response replay

Date: December 2026. Status: Accepted. Extends ADR-0003 (the
claim-then-dispatch order is unchanged; the record of *what was
answered* is new).

## Context

ADR-0003 made webhook handling idempotent by claiming the Stripe
event id in `webhook_events` before dispatching: a duplicate delivery
was skipped. But skipping is not the same as answering. A duplicate
delivery got a freshly generated `{"outcome":"DUPLICATE_SKIPPED"}`
body, not the response the first delivery received — and there was no
durable record of what was answered to Stripe at all. The ledger and
usage paths had the same shape (a unique key prevents a second write,
but nothing replays the first response). Stripe's own idempotency
contract is stronger: the first response is saved, and a retry gets
the saved response back.

## Decision

- A new table, `idempotency_keys` (Flyway V3), is the durable
  idempotency record: `(scope, key)` unique, plus `tenant_id`
  (nullable — for webhooks the tenant is unknown at claim time),
  `request_hash`, `response_status`, `response_body`, `created_at`,
  and `expires_at`. The unique constraint is the guard; two
  concurrent first executions race, one wins the insert, and the
  loser's insert fails with a constraint violation that rolls its
  transaction back — it cannot catch that and read the winner's row
  in the same transaction (the Hibernate session is unusable after a
  failed flush), so the retry happens in a fresh transaction and
  finds the winner's row (`IdempotencyStore.record` looks the key up
  before inserting). For webhooks that retry is Stripe's own
  redelivery.
- **Stripe webhooks:** scope `stripe-webhook`, key = Stripe event
  id. `StripeWebhookService.handle` checks the table first: a saved
  response means the event was already processed, return
  `DUPLICATE_SKIPPED`, and the controller replays the saved body
  verbatim (`WebhookController`). On success the response
  (`{"outcome":"PROCESSED"}`, 200) is recorded in the *same*
  transaction as the dispatch, so the record and the work commit or
  roll back together.
- **Failures are not recorded.** A handler failure leaves the
  `webhook_events` row `FAILED` and writes no idempotency response,
  so a failed event is never replayed as if it had succeeded. The
  DLQ runbook still replays from the stored event id once the claim
  is cleared.
- **Records are retained.** Webhook rows have `expires_at = NULL` —
  they are the audit trail of what was answered to Stripe. Other
  scopes (e.g. a client `Idempotency-Key` on a POST) may set an
  expiry; a cleanup job may delete expired rows only.
- Redis (`IdempotencyService`) stays a fast-path cache only. It is
  never the guarantee — a flushed Redis must not resurrect a
  duplicate.
- RLS is deliberately not enabled on `idempotency_keys`: the webhook
  handler looks a key up before any tenant is established, exactly
  like `webhook_events`. The table holds ids and small JSON response
  bodies — no card data.

## Why this shape — the Stripe model

This follows Stripe's documented idempotency contract (see
`docs/real-world-model.md`): `Idempotency-Key` on POSTs, Stripe saves
the status code and body of the first request, retries return the
saved response, keys are up to 255 chars. We implement the same
contract for our own webhook receiver, in our own table, with our
own code. The scope/key split generalises it: the same table can
serve API `Idempotency-Key` handling later without a second
mechanism.

## Alternatives considered

- **Claim-only (status quo ante, rejected):** skipping a duplicate
  without a saved response answers a question Stripe did not ask
  ("what happened the first time?") with a fresh body. It works
  today only because the body is trivial; the moment a handler
  returns anything meaningful, the duplicate and the original would
  disagree.
- **Redis-only response cache (rejected):** Redis is a cache with a
  TTL; a flushed or failed Redis loses the record and the duplicate
  is re-executed. The guarantee must be the database unique
  constraint.
- **Recording FAILED responses too (rejected):** Stripe's own
  idempotency replays saved responses including 500s, but for a
  *webhook receiver* the failure mode is different: a FAILED row is
  a work item for the DLQ runbook, not a settled answer. Recording
  it would make a redelivery return "FAILED" forever even after the
  cause was fixed and the claim cleared. The asymmetry is deliberate
  and documented in the code.
- **Storing the full Stripe payload (rejected):** the payload is
  already identifiable by event id and re-fetchable from Stripe;
  storing it would duplicate PII-adjacent data for no correctness
  gain. Only the response is stored.

## Consequences

- A duplicate Stripe delivery now receives byte-identical treatment
  to the first delivery. Tests assert this
  (`WebhookResponseReplayTest`).
- The idempotency table grows by one row per processed webhook
  event. At this project's volume that is negligible; if it ever
  matters, the cleanup is "delete rows older than N days for scopes
  that allow it" — webhook rows are excluded by design.
- The `webhook_events` table remains the dispatch audit (status,
  error message, timestamps); `idempotency_keys` is the answer
  record. Two tables with different jobs, not two sources of truth:
  the claim decides *whether* to dispatch, the idempotency record
  decides *what to answer*.
