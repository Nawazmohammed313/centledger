# centledger — data model

Source: Flyway migrations `src/main/resources/db/migration/` (V1–V2).
The schema is the contract: where the docs and the SQL disagree, the
SQL wins and the docs are wrong — fix the docs. The entity classes in
`src/main/java/com/centledger/model/` mirror these tables.

All money is **integer cents (`BIGINT`)** — no floating-point money
columns anywhere. All timestamps are `TIMESTAMPTZ`. Every
tenant-scoped table carries `tenant_id`; RLS (below) is the second
line of defence behind application scoping.

## Tenancy and row-level security

The app sets `app.current_tenant` per transaction (`SET LOCAL`)
from the JWT `tenant_id` claim. RLS policies on every tenant-scoped
table require `tenant_id = current_setting('app.current_tenant')`,
so rows for other tenants are invisible even if application code
forgets a tenant filter (ADR-0001). The app role cannot bypass RLS.

RLS is enabled on: `subscriptions`, `ledger_accounts`,
`ledger_entries`, `invoices`, `usage_records`, `dunning_attempts`.
It is **deliberately not** enabled on `outbox_events` (V2): the relay
reads across tenants by design, and the table holds ids and amounts
only — no card data, same as the Kafka payloads. `tenants` and
`plans` are shared catalogue tables, not tenant-scoped.

## Tables

### `tenants`
| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK, default `gen_random_uuid()` | |
| `slug` | TEXT UNIQUE | e.g. `acme` |
| `name` | TEXT | |
| `stripe_customer_id` | TEXT, nullable | Stripe customer in test mode |
| `created_at` | TIMESTAMPTZ | |

Tenants are seeded by Flyway; the application resolves them from the
JWT claim at request time (`TenantContext`) and never reads the table
through JPA — there is intentionally no `TenantRepository`
(see `src/main/java/com/centledger/repository/PlanRepository.java`).

### `plans` (seeded catalogue)
Seeded in V1: `starter` $29.00/14-day trial, `growth` $99.00/14-day
trial, `scale` $299.00/no trial. Prices in cents.

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK | |
| `code` | TEXT UNIQUE | e.g. `growth` |
| `name` | TEXT | |
| `price_cents` | BIGINT, `CHECK >= 0` | Monthly price in cents |
| `currency` | TEXT, default `USD` | |
| `billing_interval` | TEXT, default `MONTH` | |
| `trial_days` | INT, default 0 | |
| `stripe_price_id` | TEXT, nullable | Stripe price in test mode |

### `subscriptions`
| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK | |
| `tenant_id` | UUID → `tenants(id)` | RLS-enforced |
| `plan_id` | UUID → `plans(id)` | |
| `status` | TEXT, default `TRIALING` | `TRIALING, ACTIVE, PAST_DUE, UNPAID, CANCELED, INCOMPLETE, INCOMPLETE_EXPIRED, DUNNING` |
| `stripe_subscription_id` | TEXT UNIQUE, nullable | |
| `current_period_start`, `current_period_end` | TIMESTAMPTZ, nullable | |
| `trial_ends_at` | TIMESTAMPTZ, nullable | |
| `cancel_at_period_end` | BOOLEAN, default false | |
| `created_at`, `updated_at` | TIMESTAMPTZ | `updated_at` is the out-of-order guard for webhooks (Stripe `created` vs last write) |

Indexes: `(tenant_id)`, `(tenant_id, status)`, `(tenant_id, created_at, id)` (V2).

### `ledger_accounts`
Chart of accounts per tenant. `UNIQUE (tenant_id, code)`.

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK | |
| `tenant_id` | UUID → `tenants(id)` | |
| `code`, `name` | TEXT | e.g. `ACCOUNTS_RECEIVABLE` |
| `type` | TEXT | Account type |
| `currency` | TEXT, default `USD` | |
| `created_at` | TIMESTAMPTZ | |

### `ledger_entries` — the system of record
Append-only, hash-chained. One row per **leg**; a posting is the set
of legs sharing a `posting_id`. Corrections are reversing entries —
history is never rewritten.

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK | |
| `tenant_id` | UUID → `tenants(id)` | |
| `posting_id` | UUID | Groups the legs of one posting |
| `account_id` | UUID → `ledger_accounts(id)` | |
| `debit_cents`, `credit_cents` | BIGINT, `CHECK >= 0` | Exactly one is non-zero per leg |
| `currency` | TEXT, default `USD` | |
| `memo` | TEXT, default `''` | |
| `previous_hash` | TEXT | Hash of the previous entry (chain link) |
| `entry_hash` | TEXT UNIQUE | Hash of this entry |
| `idempotency_key` | TEXT, nullable | Replay guard (see below) |
| `posted_at` | TIMESTAMPTZ | |

**Constraints that matter:**
- `CHECK (debit_cents = 0 OR credit_cents = 0)` — a leg is a debit
  or a credit, never both.
- `UNIQUE (tenant_id, idempotency_key) WHERE idempotency_key IS NOT
  NULL` — a replayed posting returns the original posting id instead
  of double-posting.
- `entry_hash` UNIQUE — the tamper-evidence anchor for `verify-chain`.

Indexes: `(tenant_id, posted_at)`, `(posting_id)`,
`(tenant_id, posted_at, id)` (V2, keyset pagination).

### `invoices`
| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK | |
| `tenant_id` | UUID → `tenants(id)` | |
| `subscription_id` | UUID → `subscriptions(id)`, nullable | |
| `number` | TEXT | Human invoice number |
| `amount_cents` | BIGINT, `CHECK >= 0` | |
| `amount_paid_cents` | BIGINT, default 0, `CHECK >= 0` | Partial payments allowed; `PAID` only when fully paid |
| `currency` | TEXT, default `USD` | |
| `status` | TEXT, default `DRAFT` | `DRAFT, OPEN, PAID, VOID, UNCOLLECTIBLE` |
| `stripe_invoice_id` | TEXT UNIQUE, nullable | |
| `due_at` | TIMESTAMPTZ, nullable | |
| `created_at` | TIMESTAMPTZ | |

Indexes: `(tenant_id)`, `(tenant_id, status, created_at)` (V2).

### `webhook_events`
One row per Stripe event id, claimed **before** dispatch — the
primary key is the idempotency guard (ADR-0003). `status` is
`RECEIVED`, `PROCESSED`, `DUPLICATE_SKIPPED`, or `FAILED` (failed rows
are the DLQ replay input; see `docs/runbooks/dlq-replay.md`).

| Column | Type | Notes |
| --- | --- | --- |
| `id` | TEXT PK | Stripe event id, e.g. `evt_…` |
| `tenant_id` | UUID → `tenants(id)`, nullable | Resolved from the event payload |
| `event_type` | TEXT | e.g. `invoice.payment_succeeded` |
| `status` | TEXT, default `RECEIVED` | |
| `stripe_created` | BIGINT, nullable | Stripe epoch seconds (out-of-order guard) |
| `error_message` | TEXT, nullable | Failure detail for the DLQ runbook |
| `received_at`, `processed_at` | TIMESTAMPTZ | |

Index (V2): `(status, received_at)` — failed-webhook triage, newest first.

### `idempotency_keys` (V3 — DB-backed idempotency, ADR-0013)

One row per logical request, keyed by `(scope, key)`. The
`webhook_events` claim records *that* an event was seen; this table
records *what was answered*, so a duplicate delivery replays the
saved response instead of re-executing the handler. Webhook rows are
retained (`expires_at` NULL) as the audit trail of what Stripe was
told.

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK | |
| `scope` | TEXT | e.g. `stripe-webhook` |
| `idempotency_key` | TEXT | Stripe event id (webhook scope) |
| `tenant_id` | UUID → `tenants(id)`, nullable | Unknown at claim time for webhooks |
| `request_hash` | TEXT, nullable | Caller-supplied request fingerprint |
| `response_status` | INT | HTTP status returned the first time |
| `response_body` | TEXT | Response body returned the first time |
| `created_at` | TIMESTAMPTZ | |
| `expires_at` | TIMESTAMPTZ, nullable | NULL = retained; set for expirable scopes |

**Constraint:** `UNIQUE (scope, idempotency_key)` — the guard. RLS is
deliberately not enabled (the webhook handler looks a key up before
any tenant is established), same as `webhook_events`. Indexes:
`(scope, idempotency_key)`, `(expires_at) WHERE expires_at IS NOT NULL`.

### `usage_records`
| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK | |
| `tenant_id` | UUID → `tenants(id)` | |
| `subscription_id` | UUID → `subscriptions(id)` | |
| `metric` | TEXT | e.g. `api_calls` |
| `quantity` | BIGINT, `CHECK >= 0` | |
| `idempotency_key` | TEXT | Replay guard |
| `recorded_at` | TIMESTAMPTZ | |

**Constraint:** `UNIQUE (tenant_id, idempotency_key)` — a replayed
usage record is not double-counted. Indexes: `(tenant_id,
subscription_id)`, `(tenant_id, subscription_id, metric)` (V2).

### `dunning_attempts`
| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK | |
| `tenant_id` | UUID → `tenants(id)` | |
| `subscription_id` | UUID → `subscriptions(id)` | |
| `invoice_id` | UUID → `invoices(id)`, nullable | |
| `attempt_number` | INT | 1, 2, 3, … in order |
| `outcome` | TEXT | `RETRY_SCHEDULED, RETRIED, RECOVERED, EXHAUSTED, CANCELED` |
| `next_retry_at` | TIMESTAMPTZ, nullable | |
| `failure_reason` | TEXT, nullable | |
| `created_at` | TIMESTAMPTZ | |

Indexes: `(subscription_id)`, `(subscription_id, next_retry_at)` (V2).

### `outbox_events` (V2 — transactional outbox, ADR-0005, ADR-0012)
Event rows written in the same transaction as the business change
and relayed to Kafka by `OutboxRelay`. This closes the dual-write
window ADR-0005 documented in the pre-outbox design. Since ADR-0012
the ledger itself stages an event on every fresh posting, so the
relay always has work — the outbox is the PAL-style local queue, not
just a publisher utility.

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID PK | |
| `tenant_id` | UUID | Relay reads across tenants by design |
| `topic`, `event_type` | TEXT | Kafka destination + type |
| `event_id` | TEXT UNIQUE | Idempotency key for consumers |
| `partition_key`, `aggregate_id` | TEXT | Kafka partition key + aggregate |
| `payload` | TEXT | JSON event body |
| `correlation_id` | TEXT, nullable | End-to-end tracing |
| `created_at`, `published_at` | TIMESTAMPTZ | `published_at` null until relayed |
| `attempts` | INT, default 0 | Relay attempts |
| `last_error` | TEXT, nullable | Last relay failure |

Indexes: `(created_at) WHERE published_at IS NULL` (the relay's
claim query, oldest first), `(tenant_id, created_at)`.

## Invariants (enforced by constraints, not just code)

1. **Money is integer cents** — no float columns near money.
2. **Every posting balances** — debits equal credits per `posting_id`
   (checked before write; `LedgerBalanceTest`). Postings go through
   a template verified sum-to-zero for every input combination
   (ADR-0011; `LedgerTemplateTest`).
3. **Entries are append-only and hash-chained** — tampering is
   detectable via `verify-chain`; corrections are reversing entries.
4. **A webhook is processed at most once** — `webhook_events` PK
   claimed before dispatch; a duplicate replays the saved response
   from `idempotency_keys` (ADR-0013).
5. **A tenant sees only its own rows** — application scoping *and*
   Postgres RLS.
6. **Usage is not double-counted** — `usage_records
   (tenant_id, idempotency_key)` UNIQUE.
7. **An event is never lost between Postgres and Kafka** — the
   outbox row commits in the same transaction as the business change
   (ADR-0012); delivery is at-least-once, consumers deduplicate on
   `event_id`.

## What is deliberately not here

- **No `tenant_id` on `plans`.** Plans are a shared catalogue;
  tenant-specific pricing is a roadmap item, not a hidden gap.
- **No card data.** Nothing in this schema stores card numbers;
  Stripe holds payment instruments (test mode only).
