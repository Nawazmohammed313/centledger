# Alerts (centledger)

Rules: `monitoring/alert-rules.yml` (loaded by Prometheus via
`rule_files`). The file has two groups: `centledger-parser`
(pre-existing, ADR-0008 — invoice-parser outage/errors) and
`centledger-reliability` (this pass, ADR-0009). Notifications need
an Alertmanager — not bundled in the local stack — so these rules
evaluate and show in the Prometheus UI; each one names the runbook
that fixes it. Dashboards: `monitoring/grafana-dashboard.json`
(overview) and `monitoring/grafana-scalability-dashboard.json`
(this pass).

| Alert | Condition | Severity | Runbook |
|---|---|---|---|
| `CentledgerParserDown` | `up{job="centledger-parser"} == 0` for 1m | warning | ADR-0008 |
| `CentledgerParserErrors` | `increase(centledger_parser_requests_total{outcome="error"}[5m]) > 0` | warning | ADR-0008 |
| `CentledgerApiDown` | `up{job="centledger-api"} == 0` for 1m | critical | `docs/runbooks/incident.md` |
| `CentledgerOutboxLagHigh` | `centledger_outbox_unpublished > 100` for 5m | warning | `docs/runbooks/dlq-replay.md` |
| `CentledgerOutboxOldestHigh` | `centledger_outbox_oldest_unpublished_age_seconds > 300` for 5m | warning | `docs/runbooks/dlq-replay.md` |
| `CentledgerErrorRateHigh` | 5xx rate > 1% for 5m | warning | `docs/runbooks/incident.md` |
| `CentledgerP99High` | p99 > 300 ms for 10m | warning | `docs/scalability.md` |
| `CentledgerWebhookFailures` | `increase(centledger_webhooks_received_total{outcome="FAILED"}[15m]) > 0` | warning | `docs/runbooks/dlq-replay.md` |

## What is deliberately not alerted on

- **Kafka consumer lag:** this service has no Kafka consumers yet
  (publishing only), so there is no lag to alert on. When the first
  consumer lands, it must export a lag metric with its alert — not
  before.
- **Outbox lag below the thresholds:** 100 rows / 5 minutes is the
  paging line. A relay that is merely behind (a burst) drains on its
  own; paging on any lag would page on every burst.

## Tuning guidance

Thresholds are starting points for the local stack, not SLAs. After
the first real load run (`docs/load-test-results.md`), set the p99
and error-rate thresholds from measured baselines, and set the
outbox thresholds from the measured drain rate under burst load.
