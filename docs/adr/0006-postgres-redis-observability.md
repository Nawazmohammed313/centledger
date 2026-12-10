# ADR-0006: One Postgres per service boundary, Redis as cache, Prometheus/Grafana for observability

Date: December 2026. Status: Accepted.

## Context

Three stateful needs compete: durable money state, fast idempotency
lookups, and visibility into a system whose failures are silent by
default (a missed webhook looks like nothing happened).

## Decision

- **Postgres is the only durable store for the Java API.** One
  database, one schema, Flyway migrations. The invoice-parser stores
  nothing. (A second Postgres per service would be the textbook
  microservice answer; with two services, one of which is stateless,
  it buys nothing but operational cost. Revisit if the parser ever
  needs durable state.)
- **Redis is a cache, never a source of truth.** Idempotency keys
  live in Postgres unique constraints; Redis only short-circuits the
  lookup. If Redis is down, requests still work.
- **Observability:** Spring Actuator + Micrometer Prometheus
  (`/actuator/prometheus`), Prometheus scrape config and a Grafana
  dashboard in `monitoring/`. A billing system that cannot show its
  p99, error rate and consumer lag is not operable.

## Alternatives considered

- **Redis as the idempotency store (rejected):** see ADR-0003 — a
  cache flush would re-enable double-charging.
- **A second database for the parser (rejected):** stateless by
  design (ADR-0004); adding durable state would create a second
  system of record for parsed invoices.
- **Logs-only observability (rejected):** logs answer "what
  happened"; metrics answer "is it happening now, and how badly".
  Billing needs both, and the DLQ/incident runbooks assume metrics
  exist.
- **Hosted APM (deferred):** fine in production; overkill for a
  portfolio project where Prometheus + Grafana show the same signals.

## Consequences

- `docker compose up` includes Prometheus and Grafana (see
  `docker-compose.yml`); the dashboard JSON is importable as-is.
- Kafka lag has no panel: this service has no Kafka consumers yet
  (publishing only), so there is no lag metric to show — see
  `docs/observability.md`. The dashboard instead shows the outbox
  relay lag that does exist (`centledger_outbox_unpublished`), which
  is the equivalent "is the pipeline stuck" signal for this service.
  When the first consumer lands, it must export a lag metric with
  its alert, and the dashboard gains a panel for it.
