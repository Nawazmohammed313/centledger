# Failure modes (centledger)

What happens when each dependency fails. "Fail open" means the
service keeps serving; "fail closed" means it refuses rather than
risk a wrong answer. Detection and recovery are per row; the chaos
script (`scripts/chaos-test.sh`) proves rows 1–3 on the local stack.

| Dependency | Failure | Behaviour | Detection | Recovery |
|---|---|---|---|---|
| Kafka down | Broker unreachable | **Fail safe:** webhook handling and ledger writes keep working; events wait in the outbox (durable in Postgres) | Outbox unpublished gauge + oldest-age gauge; `OutboxHealthIndicator` DOWN after 10 min / 1,000 rows; alert `CentledgerOutboxLagHigh` | Restart Kafka; relay drains automatically; no action on the data |
| Kafka down | Publish fails mid-batch | **Fail safe:** row stays unpublished, `attempts`+1, `last_error` recorded; relay retries next poll; breaker opens and fails fast | `centledger.outbox.failed` counter; relay logs | Automatic on broker return |
| Kafka poison event | Bad payload on a topic | **Fail safe:** goes to `centledger.dlq.v1`; consumers never stall on one record | DLQ runbook; webhook FAILED rows | Fix cause, republish with the same `eventId` |
| Redis down | Cache unreachable | **Fail open:** idempotency falls back to Postgres claims; balance reads compute directly | Warn logs | Automatic on Redis return |
| Postgres down | DB unreachable | **Fail closed:** readiness DOWN, pod leaves rotation; webhook handling fails (Stripe retries the delivery); nothing half-written (single-tx writes + claims) | Readiness probe; alert `CentledgerApiDown` | Restart Postgres; app recovers; outbox drains; Stripe redelivers |
| Postgres slow | Pool exhausted / slow queries | **Degrade:** Hikari leak detection logs at 30 s; requests time out rather than queueing forever | Hikari metrics, p99 alert | Scale pool/read replicas |
| Stripe unreachable | API timeout (drift fetch) | **Fail safe:** drift report runs on the caller-supplied snapshot; an empty snapshot means "no Stripe data supplied", not "no drift" | Drift report output | Retry the drift fetch |
| Invoice-parser down | Parser unreachable | **Degrade by design (ADR-0008):** parse/match returns 503; billing is unaffected | Alert `CentledgerParserDown` | Restart parser; API does not depend on it being healthy |
| Downstream slow (any) | Latency spike | **Bounded:** timeouts everywhere (see `docs/reliability.md`); retries use full jitter | p99 alert | Fix the downstream |

## What is never done

- Never re-charge a customer to fix a webhook — replay re-applies
  state; charging is Stripe's job.
- Never delete webhook or DLQ records to "clear" a problem.
- Never replay with a new `eventId` (double-apply risk).
- Never "fix" a failed hash-chain verification by recomputing hashes;
  corrections are reversing entries.
- Never bypass the outbox with a direct publish.
- Never hand-edit `webhook_events` to force a replay.
