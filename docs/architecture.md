# Architecture

centledger is a multi-tenant SaaS billing ledger. This document is the
C4-style overview: context, containers, components, data model, state
machines, event contracts and security. Code references are file paths
so every claim can be checked.

Project date: December 2026. This is a new portfolio project; all data
is synthetic and all load figures are measured locally or labelled as
targets (see `load-test-results.md`).

## C4 — Level 1: System context

```
                ┌──────────────────┐
                │  SaaS customer   │
                │  (tenant admin / │
                │   billing ops)   │
                └────────┬─────────┘
                         │ HTTPS + JWT (tenant_id claim)
                         ▼
┌──────────────┐   ┌────────────────────────────┐   ┌──────────────┐
│  Stripe      │──▶│  centledger API            │──▶│  Invoice     │
│  (test mode) │   │  Java 21 / Spring Boot 3   │   │  parser      │
│  webhooks    │   │  PostgreSQL · Redis · Kafka│   │  Python /    │
└──────────────┘   └────────────────────────────┘   │  FastAPI     │
                         │                           └──────────────┘
                         ▼
                ┌──────────────────┐
                │  Prometheus /    │
                │  Grafana         │
                └──────────────────┘
```

Stripe is the payment source of truth for charges; centledger is the
system of record for what was billed, to whom, and whether the ledger
balances. The invoice parser is a separate service so a parsing
failure can never take down billing.

## C4 — Level 2: Containers

| Container | Tech | Responsibility |
|---|---|---|
| `api` | Java 21, Spring Boot 3.3 | Subscriptions, ledger, webhooks, usage, drift |
| `postgres` | PostgreSQL 16 | All state; Flyway migrations; RLS |
| `redis` | Redis 7 | Idempotency fast-path cache (not source of truth) |
| `kafka` | Apache Kafka 3.7 | Billing domain events (see `event-contracts.md`) |
| `invoice-parser` | Python 3.12, FastAPI | Parse + match synthetic invoices; stateless, no DB; `/health`, `/health/ready`, `/metrics` |
| `prometheus` / `grafana` | Prometheus, Grafana | Metrics + dashboard (`monitoring/`); the parser has its own scrape job (`centledger-parser`) |

`docker-compose.yml` starts all of them with one command. Service
map (which parts are services, which stay in the API, and why):
[`docs/service-map.md`](service-map.md) — the ledger is a module in
the API with a named extraction path (ADR-0007); the parser client
(`InvoiceParserClient`: timeouts, retries, circuit breaker, 503 when
down) is ADR-0008. Kubernetes manifests for both services are in
`k8s/` (the API's are in `app.yaml`, the parser's in `parser.yaml`).

## C4 — Level 3: Components (Java API)

```
web/            REST controllers, DTO validation, GlobalExceptionHandler
  SubscriptionController, LedgerController, WebhookController,
  UsageAndBillingController, InvoiceParserController (parse/match via the parser service)
service/        Business rules — no HTTP, no SQL in these classes
  LedgerService          balanced postings, hash chain, idempotency
  ProrationService       integer-cents proration, half-up rounding
  StripeWebhookService   signature verify → claim event id → dispatch
  DunningService         +1d / +3d / +7d retry schedule, recovery
  UsageMeteringService   idempotent usage recording + aggregation
  DriftDetectionService  local vs Stripe state comparison
  BillingEventPublisher  Kafka events (tenant id = partition key)
  IdempotencyService     Redis fast-path (Postgres is the guarantee)
  InvoiceParserClient    REST client for the parser service: 1 s connect /
                         5 s read timeouts, ≤2 retries (5xx/I-O only),
                         circuit breaker, 503 when the parser is down
  Money / HashChainService  value objects / SHA-256 chain
config/         TenantContext, TenantFilter, StripeConfig, KafkaConfig
security/       SecurityConfig — OAuth2 JWT resource server, RBAC
model/ + repository/  JPA entities + Spring Data repositories
```

## Data model

```
tenants (id, slug, name, stripe_customer_id)
plans   (id, code, name, price_cents, currency, billing_interval, trial_days, stripe_price_id)
subscriptions (id, tenant_id → tenants, plan_id → plans, status,
               stripe_subscription_id UNIQUE, current_period_start/end,
               trial_ends_at, cancel_at_period_end)
ledger_accounts (id, tenant_id, code, name, type, currency)  UNIQUE(tenant_id, code)
ledger_entries  (id, tenant_id, posting_id, account_id, debit_cents,
                 credit_cents, currency, memo, previous_hash, entry_hash UNIQUE,
                 idempotency_key, posted_at)
                 CHECK (debit=0 OR credit=0); UNIQUE(tenant_id, idempotency_key)
invoices (id, tenant_id, subscription_id, number, amount_cents,
          amount_paid_cents, currency, status, stripe_invoice_id UNIQUE, due_at)
webhook_events (id = Stripe event id PK, tenant_id, event_type, status,
                stripe_created, error_message, received_at, processed_at)
usage_records (id, tenant_id, subscription_id, metric, quantity,
               idempotency_key, recorded_at)  UNIQUE(tenant_id, idempotency_key)
dunning_attempts (id, tenant_id, subscription_id, invoice_id,
                  attempt_number, outcome, next_retry_at, failure_reason)
```

Full DDL + RLS policies: `src/main/resources/db/migration/V1__init.sql`.

## State machines

### Subscription

```
TRIALING ──trial ends / first payment──▶ ACTIVE
ACTIVE ──payment fails──▶ PAST_DUE ──dunning──▶ DUNNING ──pay──▶ ACTIVE
DUNNING ──3 retries exhausted──▶ UNPAID
ACTIVE / TRIALING ──cancel──▶ CANCELED (immediately, or at period end)
INCOMPLETE ──payment succeeds──▶ ACTIVE; ──expires──▶ INCOMPLETE_EXPIRED
```

Dunning is a local-only state; Stripe sees it as `past_due`
(`DriftDetectionService.normalise`). Status mapping from Stripe is in
`StripeWebhookService.mapStripeStatus`.

### Invoice

```
DRAFT ──▶ OPEN ──payment succeeds──▶ PAID
OPEN ──payment fails──▶ (stays OPEN, dunning starts) ──▶ UNCOLLECTIBLE / VOID
```

### Webhook event

```
RECEIVED ──▶ PROCESSED
RECEIVED ──▶ DUPLICATE_SKIPPED   (event id already present)
RECEIVED ──▶ FAILED              (handler error; see DLQ runbook)
```

## Security

- **Auth:** OAuth2 JWT resource server (`SecurityConfig`). The JWT
  carries a `tenant_id` claim; `TenantFilter` puts it in
  `TenantContext` (ThreadLocal, cleared per request). A local demo
  issuer mints tokens for development (15-min access, rotating
  refresh with reuse detection, logout/session revocation, TOTP);
  a real IdP replaces it by configuration. Full detail: `SECURITY.md`.
- **RBAC:** reads need any authenticated role; writes need Owner or
  Admin — canonical `OWNER`/`ADMIN`, legacy `TENANT_ADMIN`/`BILLING_OPS`
  still honoured (`@PreAuthorize` on controllers). Roles come from
  the JWT's `roles` claim, mapped by a
  `JwtAuthenticationConverter` in `SecurityConfig` — Spring's default
  converter only reads the `scope` claim, so without it no token could
  ever satisfy a role check. Tested in `SecurityFilterChainTest` and
  `security/AuthMatrixTest`.
- **Tenant isolation, two layers:** (1) every repository query is
  scoped by `tenant_id`; (2) Postgres RLS policies in `V1__init.sql`
  require `app.current_tenant` to match the row's `tenant_id`.
  Tests: `TenantIsolationTest`.
- **Stripe webhook auth:** HMAC signature verification with the
  endpoint secret, before any payload is parsed
  (`StripeWebhookService.handle`). Test mode only — `StripeConfig`
  refuses a non-`sk_test_` key at startup.
- **Secrets:** `.env` (git-ignored), never committed; `.env.example`
  documents the variables. No secret appears in code, logs or tests.
- **Money:** integer cents everywhere (`Money`); no floating point.
- **Audit:** append-only ledger, hash-chained; corrections are
  reversing entries, never edits.

## Observability

- Actuator: `/actuator/health`, `/actuator/metrics`,
  `/actuator/prometheus` (exposed in `application.yml`).
- Prometheus scrape config: `monitoring/prometheus.yml`.
- Grafana dashboard: `monitoring/grafana-dashboard.json` — HTTP rate,
  p99 latency, JVM heap, outbox relay lag. (Kafka consumer lag has no
  panel: there are no consumers yet, so there is no lag metric —
  see `docs/observability.md`.) Import it into Grafana and point
  it at the Prometheus data source.
- Structured error responses: `GlobalExceptionHandler` (no stack
  traces in responses). Webhook failures are stored with the error
  message on the `webhook_events` row for the DLQ runbook.

## What is deliberately not here (yet)

- Transactional outbox for Kafka publishing — see ADR-0005. Today
  publishing is at-least-once with a logged failure; consumers are
  idempotent, so the gap is bounded and documented, not hidden.
- A Next.js dashboard — the API is the product surface. A dashboard
  would read the same endpoints; see `CHANGELOG.md` roadmap.
- Live Stripe — test mode only, by design.
