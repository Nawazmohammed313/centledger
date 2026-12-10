# Observability (centledger)

Decisions: ADR-0009. Alerts: `docs/alerts.md`. Dashboards:
`monitoring/grafana-dashboard.json` (overview) and
`monitoring/grafana-scalability-dashboard.json` (this pass).

## What is wired up

- **Spring Boot Actuator:** `health`, `info`, `metrics`, `prometheus`
  are exposed (`application.yml`). `GET /actuator/health` is the
  readiness signal; liveness and readiness probes are enabled.
- **Prometheus:** scrapes `api:8080/actuator/prometheus` every 15 s
  (`monitoring/prometheus.yml`); alert rules in
  `monitoring/alert-rules.yml` are loaded via `rule_files`.
- **Grafana:** dashboards in `monitoring/` — the overview dashboard
  plus the scalability dashboard (8 panels: outbox lag, webhook
  outcomes, HTTP p99, errors, pool).
- **Structured logging:** `logback-spring.xml` — logfmt with
  `correlationId`, `traceId`, `spanId`; `CorrelationIdFilter`
  generates/propagates `X-Correlation-Id` on every HTTP request and
  the outbox relay stamps it onto every Kafka header.
- **Metrics:** `CentledgerMetrics` — webhooks by type + outcome,
  outbox published/failed counters, unpublished-row and oldest-age
  gauges. The Prometheus registry was missing from the pom and is
  now present, so `/actuator/prometheus` works.
- **Distributed tracing:** micrometer-tracing-bridge-otel + OTLP
  exporter; Jaeger all-in-one in `docker-compose.yml`. Sampling 1.0
  locally, 0.1 in the k8s ConfigMap.
- **Health/readiness:** liveness + readiness probes (DB, Redis,
  Kafka), plus `OutboxHealthIndicator` (DOWN when the oldest
  unpublished row is older than 10 minutes or 1,000 rows are
  unpublished).

## What is NOT wired up (stated, not faked)

- **Kafka consumer lag:** this service has no Kafka consumers yet
  (publishing only), so there is no lag metric. When the first
  consumer lands, it must export a lag metric with its alert.
- **No Alertmanager in the local stack:** alert rules evaluate and
  show in Prometheus; notifications need an Alertmanager wired up
  later.
- **No screenshot is bundled:** no benchmark or long run has been
  executed, so there is no real Grafana screenshot to show. A
  screenshot belongs here after the first real run.

## Key metrics to watch

| Signal | Source | Why |
|---|---|---|
| `centledger_webhooks_received_total` by type + outcome | Prometheus | Webhook health per Stripe event type |
| `centledger_outbox_unpublished` / oldest age | Prometheus | Relay lag — see `docs/runbooks/dlq-replay.md` |
| `http_server_requests_seconds` p99 | Prometheus / Grafana | Latency vs the 300 ms target |
| Drift report | `POST /api/v1/billing/drift` | The detector for a missed subscription change |
| Hash-chain verification | `POST /api/v1/ledger/verify` | Ledger integrity |
