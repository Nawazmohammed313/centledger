# Runbook: incident response (billing)

Short version: protect the ledger first, then the customer, then the
root cause. Billing incidents are money incidents — a wrong fix is
worse than a slow fix.

## Severity guide

| Severity | Example | First action |
|---|---|---|
| SEV-1 | Ledger does not balance; duplicate charges suspected | Freeze new postings; page the on-call; check `verify-chain` |
| SEV-2 | Webhooks failing; dunning not running | Check `webhook_events` FAILED rows; check Stripe status |
| SEV-3 | Drift report shows mismatches; parser exceptions piling up | Triage drift / exception queue; no customer impact yet |

## 1. Check the ledger before anything else

```bash
curl -s "$API/api/v1/ledger/verify-chain" -H "Authorization: Bearer $TOKEN"
# {"valid": true} — chain intact. {"valid": false} — SEV-1, stop and escalate.
```

If the chain is invalid, do **not** post corrections until the
tampered / missing entries are identified from the `previous_hash`
sequence and the Stripe records. Corrections are reversing entries.

## 2. Check webhooks and drift

```sql
SELECT event_type, status, COUNT(*) FROM webhook_events
GROUP BY event_type, status;
```

Then run the drift report (`POST /api/v1/billing/drift` with a
Stripe snapshot). Drift is expected in small amounts (webhook delay);
a sudden spike means webhooks are failing — see `dlq-replay.md`.

## 3. Check the services

- `docker compose ps` / `docker compose logs api invoice-parser`
- Prometheus: `http_server_requests_seconds` (p99), error rate;
  Grafana dashboard `monitoring/grafana-dashboard.json`
- Kafka consumer lag (dashboard panel 4)

## 4. Communicate

- What happened, in money terms (how many tenants, how many
  invoices, amounts in cents — never "a lot").
- What is frozen / safe, what is still unknown.
- Next update time. Do not promise a fix time before diagnosis.

## 5. After the incident

- Reversing entries for any wrong postings (never edits/deletes).
- A note in `CHANGELOG.md` (Unreleased → dated entry) describing
  what happened and what changed.
- A regression test named after the incident, in the area that failed
  (webhook idempotency, proration, ledger balance, tenant isolation).
