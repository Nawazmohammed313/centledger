# Architecture

centledger is a multi-tenant SaaS billing ledger. This document is the
C4-style overview: context, containers, components, data model, state
machines, event contracts and security. Code references are file paths
so every claim can be checked.

Project date: December 2026. This is a new portfolio project; all data
is synthetic and all load figures are measured locally or labelled as
targets (see `load-test-results.md`).

## Real-world model

centledger is **modelled on Adyen's published architecture** — the
Java monorepo, PostgreSQL as the store, double-entry templates
verified sum-to-zero, and the stateless PAL edge with a local
Postgres queue + forwarder — with Stripe's ledger, webhook and
idempotency contracts for the payment-facing side. The full
attribution, with exact source posts and a list of what was
deliberately *not* copied, is in
[`docs/real-world-model.md`](real-world-model.md). The code is all
original: Adyen's implementation is closed-source, nothing was
copied, and there is no affiliation.

The three Adyen patterns that shape this document:

1. **Templates are the only way to post** (ADR-0011): every posting
   goes through a `LedgerTemplate` verified to sum to zero for every
   combination of input amounts.
2. **The edge never writes the ledger's database** (ADR-0012): the
   API writes only its local PostgreSQL; billing events reach Kafka
   through a transactional outbox table + relay, never a direct send.
3. **Availability at the edge, consistency in accounting**: a
   posting commits in one transaction; Kafka fan-out may lag without
   blocking the write.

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
  LedgerService          template postings, balanced-posting enforcement, hash chain, idempotency
  LedgerTemplate         double-entry template + symbolic sum-to-zero verification (ADR-0011)
  LedgerTemplates        built-in template registry, verified at class-load time
  ProrationService       integer-cents proration, half-up rounding
  StripeWebhookService   signature verify → idempotency replay check → claim event id → dispatch
  IdempotencyStore       DB-backed idempotency records with saved-response replay (ADR-0013)
  DunningService         +1d / +3d / +7d retry schedule, recovery
  UsageMeteringService   idempotent usage recording + aggregation
  DriftDetectionService  local vs Stripe state comparison
  BillingEventPublisher  stages billing events into the outbox (ADR-0012)
  OutboxService / OutboxRelay / OutboxKafkaPublisher
                         transactional outbox: stage in the business transaction,
                         relay to Kafka afterwards (PAL pattern)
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
idempotency_keys (id, scope, key, tenant_id NULL, request_hash,
                 response_status, response_body, created_at, expires_at NULL)
                 UNIQUE(scope, key) — the durable idempotency record (ADR-0013, V3)
outbox_events (id, tenant_id, topic, event_id UNIQUE, partition_key,
               aggregate_id, event_type, payload, correlation_id,
               created_at, published_at, attempts, last_error)
               — the PAL-style local queue (ADR-0012, V2)
invoices (id, tenant_id, subscription_id, number, amount_cents,
          amount_paid_cents, currency, status, stripe_invoice_id UNIQUE, due_at)
webhook_events (id = Stripe event id PK, tenant_id, event_type, status,
                stripe_created, error_message, received_at, processed_at)
usage_records (id, tenant_id, subscription_id, metric, quantity,
               idempotency_key, recorded_at)  UNIQUE(tenant_id, idempotency_key)
dunning_attempts (id, tenant_id, subscription_id, invoice_id,
                  attempt_number, outcome, next_retry_at, failure_reason)
```

Full DDL + RLS policies: `src/main/resources/db/migration/V1__init.sql`
(schema + RLS), `V2__outbox_and_indexes.sql` (outbox),
`V3__idempotency_keys.sql` (idempotency records). Templates are code,
not rows: there is no templates table — a template is a reviewed
definition in `LedgerTemplates`, not runtime data (ADR-0011).

## The ledger, end to end

A posting enters through exactly one path:

1. The caller picks a template (`subscription_charge`,
   `proration_change`, or the manual `two_leg_posting`) and supplies
   amount names → integer cents and account roles → account ids.
2. The template is verified sum-to-zero *symbolically* — for each
   amount name, debit coefficients minus credit coefficients must be
   0 — so the expansion balances for every input, not just this one.
3. `LedgerService` re-checks the expanded legs, writes one
   hash-chained row per leg, and stages a `ledger.posting.created`
   event into `outbox_events` — all in **one database transaction**.
   If any step fails, nothing is written and no event is owed.
4. `OutboxRelay` publishes the staged row to Kafka afterwards. A
   crash between the broker ack and marking the row published causes
   a redelivery, which consumers deduplicate on `eventId`. Delivery
   is at-least-once; exactly-once is not claimed (ADR-0012).

Money is integer cents everywhere (`Money`, `long`); no floating
point. Corrections are reversing entries, never edits. Balances are
recomputed by replaying legs; the hash chain is verified by
recomputation (`verifyChain`).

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
RECEIVED ──▶ PROCESSED   (response recorded in idempotency_keys)
RECEIVED ──▶ DUPLICATE_SKIPPED   (event id already present, or saved response replayed)
RECEIVED ──▶ FAILED              (handler error; see DLQ runbook; no response recorded)
```

A duplicate of a *processed* event replays the saved response body
verbatim. A duplicate of a *failed* event has no saved response and
is answered with the standard duplicate body — it is never replayed
as a success (ADR-0013).

### Outbox event (PAL queue)

```
STAGED ──relay publishes──▶ PUBLISHED
STAGED ──publish fails──▶ STAGED (attempts + 1, last_error recorded; retried next poll)
```

Rows are never auto-deleted or auto-dead-lettered — skipping a failed
row would reorder a tenant's events.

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
  Tests: `TenantIsolationTest`. Two tables deliberately have no RLS:
  `outbox_events` (the relay reads across tenants by design) and
  `idempotency_keys` (the webhook handler looks a key up before any
  tenant is established) — both hold ids and small JSON bodies, no
  card data.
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

## Honest limits

- **Not a production system.** No live cloud deployment, no live
  Stripe keys, no measured Java latency/throughput figures. The
  ledger has been exercised in unit/integration tests, not under
  production load. Do not present it as production-ready.
- **No scale numbers are claimed.** Adyen's figures (50 rows per
  payment, thousands of inserts/sec, 50 TB clusters) describe
  Adyen, not this project. centledger is one Postgres database.
- **Templates cover postings, not the whole business yet.** The
  invoice-paid webhook flow does not post through a template yet —
  it is gated on per-tenant account provisioning (ADR-0011).
- **No Kafka consumers exist yet.** Events are published to Kafka;
  nothing in this repo consumes them. The outbox relay lag is the
  metric that matters until a consumer lands.
- **A Next.js dashboard exists** (`frontend/`) — the API is the
  product surface and the dashboard reads the same endpoints.
- **Live Stripe — test mode only, by design.**
