# Runbook: DLQ / failed-webhook replay

## When to use this

- A `webhook_events` row has `status = FAILED`, or
- An event is on `centledger.dlq.v1`, or
- The drift report (`POST /api/v1/billing/drift`) shows a
  subscription whose local state disagrees with Stripe.

## Principles

1. **Never re-charge a customer to fix a webhook.** Replay
   re-applies state; charging is Stripe's job, triggered by Stripe.
2. **Replay is idempotent by construction.** Re-running a handler
   for an already-processed event id returns `DUPLICATE_SKIPPED`;
   re-applying a paid invoice is a no-op (status check in
   `StripeWebhookService.handleInvoicePaid`).
3. **Fix the cause before replaying**, or the replay fails the same way.

## Diagnose

```sql
-- Failed webhooks, most recent first
SELECT id, event_type, status, error_message, received_at
FROM webhook_events WHERE status = 'FAILED'
ORDER BY received_at DESC LIMIT 20;

-- Drift: compare with the Stripe dashboard / API for these ids
SELECT stripe_subscription_id, status FROM subscriptions
WHERE status IN ('PAST_DUE', 'DUNNING', 'UNPAID');
```

## Replay a failed webhook

1. Find the Stripe event id (the `webhook_events.id`, e.g.
   `evt_test_...`).
2. In the Stripe dashboard (test mode), find the event and confirm
   what it should have done (invoice paid? subscription updated?).
3. If the failure was transient (DB/Redis down), re-deliver from
   Stripe: Dashboard → Developers → Webhooks → endpoint → event →
   "Resend". The handler will claim the event id; if it was already
   processed, the resend is skipped as a duplicate — that is correct.
4. If the failure was a bug, fix it, deploy, then resend from Stripe
   as above. Do not hand-edit `webhook_events` to force a replay.
5. Verify: the row's `status` becomes `PROCESSED` and the
   subscription/invoice state matches Stripe. Re-run the drift
   report to confirm zero drift for that subscription.

## Replay a DLQ Kafka event

1. Read the DLQ record: it carries the original payload, topic,
   `eventId`, and the error.
2. Fix the consumer cause (schema, downstream outage, bug).
3. Republish the original payload to its source topic with the
   **same `eventId`** so consumers deduplicate if it was partially
   applied. Do not generate a new event id for a replay.
4. Confirm the consumer's idempotency check skipped or applied it
   exactly once (check the ledger posting count for that
   `idempotency_key`).

## If a customer was double-charged (should not happen)

1. Stop: do not replay anything else for that subscription.
2. Confirm in Stripe (test mode: confirm the duplicate charge exists)
   and in the ledger (`ledger_entries` for the subscription's
   idempotency key — there should be one posting, not two).
3. Refund via Stripe, post a reversing ledger entry (never edit the
   original), and write up the incident with the event ids involved.

## Partial payments and dunning (added Dec 2026)

- A `payment_succeeded` webhook with `amount_paid` below the invoice
  amount records the partial payment and leaves the invoice OPEN; it is
  not a failure and not a DLQ case. The remainder arriving later marks
  it PAID. Do not manually mark a partially-paid invoice PAID.
- A webhook for an unknown Stripe subscription status fails the row
  (`FAILED`) rather than guessing `past_due`. Extend
  `StripeWebhookService.mapStripeStatus` for the new status, then replay
  the stored event id.
- Dunning attempts are deduped per invoice: two failure events for the
  same invoice consume one attempt. If dunning looks "stuck" at attempt
  1, check whether both failures reference the same invoice id.
- See `EDGE_CASES.md` for the full edge-case table.

## Outbox lag (added Dec 2026, ADR-0009)

A stuck outbox relay looks like this: webhooks process fine, the
ledger is correct, but downstream consumers see nothing new. Diagnose
before touching anything:

```sql
-- unpublished rows, oldest first
SELECT id, topic, event_type, tenant_id, attempts, last_error, created_at
FROM outbox_events WHERE published_at IS NULL
ORDER BY created_at LIMIT 20;
```

- **Kafka down:** rows accumulate with `attempts` rising and
  `last_error` naming the broker. Fix Kafka; the relay drains
  automatically. Do not hand-publish rows.
- **`attempts` stuck at 0, no `last_error`:** the relay is not running
  — check the app logs for the relay's poll (it runs every 1 s) and
  that `@EnableScheduling` is on the application class.
- **One row failing while others publish:** a poison event. Read its
  `last_error`, fix the cause, and let the relay retry it — rows are
  never auto-deleted or auto-dead-lettered, so a stuck row stays
  visible until it publishes.
- **Alerts:** `CentledgerOutboxLagHigh` (> 100 unpublished rows for
  5 min) and `CentledgerOutboxOldestHigh` (oldest row > 5 min) page
  on this; the `OutboxHealthIndicator` also takes the pod out of
  rotation when the lag is severe (10 min / 1,000 rows).
