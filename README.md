# centledger

[![CI](https://img.shields.io/badge/CI-pending%20first%20push-lightgrey)](.github/workflows/ci.yml)
[![Java 21](https://img.shields.io/badge/Java-21-blue)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot 3](https://img.shields.io/badge/Spring%20Boot-3.3-brightgreen)](https://spring.io/projects/spring-boot)
[![License: Proprietary](https://img.shields.io/badge/License-Proprietary%20%E2%80%94%20All%20Rights%20Reserved-red)](LICENSE)
[![Python 3.12](https://img.shields.io/badge/Python-3.12-yellow)](invoice-parser/)

> **CI status:** the workflow in [`.github/workflows/ci.yml`](.github/workflows/ci.yml) has not run yet — this repository has not been pushed to GitHub. The badge above is a placeholder, not a passing build; it becomes a live status badge on the first push.

> **Copyright (c) 2026 Mohammed Nawaz. All rights reserved. No part of this repository may be copied, reproduced, distributed, or used without written permission. This is not open-source software.**

> **Multi-tenant SaaS billing ledger in Java 21 / Spring Boot — double-entry, hash-chained, Stripe-idempotent — built to solve the "did we bill the right customer, the right amount, exactly once?" problem at billing-system scale.**

centledger is the billing system of record for a multi-tenant SaaS
product: plans, trials, proration, dunning and usage metering, with a
double-entry ledger that balances to the cent, an audit trail nobody
can quietly edit, and Stripe webhooks that can be retried, duplicated
or delivered out of order without ever double-charging a customer.
A separate Python/FastAPI service parses invoices and matches them to
the ledger, surfacing anything uncertain for human review.

> **Attribution and scope — read this first.** This is an **original
> project, built December 2026, inspired by Gopal Sabhadiya's publicly
> described FinTech ledger / Stripe SaaS billing work**. It is **not a
> fork**, contains **no copied code** and **no client data**, and claims
> no affiliation with him. All tenants, customers, amounts and invoices
> are **synthetic**. No figures from any other project ($50M/year,
> 99.99% accuracy, 500K users, or similar) are presented as this
> project's results. Every number in this README is either a measured
> local result (labelled with method and date) or a design target
> (labelled "target").

> **Deployment — local-only for now.** Run with `docker compose up`
> (see [How to run (one command)](#how-to-run-one-command)); Kubernetes
> manifests in [`k8s/`](k8s/) define the API and the invoice-parser for
> a local cluster. There is **no live cloud deployment and no live demo
> URL** — no Render / Fly.io / Railway / AWS EKS deploy step, no
> container-registry push, and no domain.

## Why this matters

Billing is where "eventual consistency" meets real money. Stripe
delivers webhooks at-least-once, payments fail and get retried,
customers change plans mid-cycle, and ten tenants share one database.
Most billing bugs are not crashes — they are silent: a duplicate
webhook that double-posts revenue, a proration that is off by a cent,
a cross-tenant read nobody notices. centledger is built around the
invariants that prevent silent billing bugs:

1. **Money is integer cents** — no floating point anywhere near money.
2. **Every posting balances** — debits equal credits, to the cent, or
   nothing is written.
3. **Entries are append-only and hash-chained** — tampering is
   detectable, corrections are reversing entries.
4. **A webhook is processed at most once** — the Stripe event id is
   claimed before any handler runs.
5. **A tenant sees only its own rows** — application scoping *and*
   Postgres row-level security.

## Architecture (text diagram)

```
  SaaS tenant ──HTTPS + JWT (tenant_id)──▶ centledger API (Java 21 / Spring Boot 3)
  Stripe (test mode) ──signed webhook───▶   ├─ Subscriptions · Proration · Dunning
  Invoice text/CSV ────────────────────▶   ├─ Double-entry ledger (hash-chained)
                                             ├─ Usage metering · Drift detection
                                             └─ Kafka billing events
  centledger API ──▶ PostgreSQL 16 (RLS, Flyway) · Redis (idempotency cache)
                 ──▶ Kafka 3.7 (subscription / ledger / invoice topics)
                 ──▶ invoice-parser (Python 3.12 / FastAPI)
  API ──/actuator/prometheus──▶ Prometheus ──▶ Grafana dashboard
```

Full C4-style architecture, data model, state machines and security
notes: [`docs/architecture.md`](docs/architecture.md). Event
contracts: [`docs/event-contracts.md`](docs/event-contracts.md).
Service map (API, ledger, parser — what is a service, what stays in
the API, and why): [`docs/service-map.md`](docs/service-map.md).

## How this maps to Adyen

centledger is modelled on **Adyen's published architecture** — the
patterns, not the code. Adyen's implementation is closed-source;
everything here is original code, and there is no affiliation. Full
attribution with exact source posts:
[`docs/real-world-model.md`](docs/real-world-model.md).

| Adyen pattern (published) | What centledger does | Where |
|---|---|---|
| Accounting records only via **templates**, mathematically verified sum-to-zero | `LedgerTemplate` / `LedgerTemplates`: every posting goes through a template whose per-amount debit/credit coefficients are proved to net to 0 — for every input, not just one test case. A non-zero-sum template cannot be constructed. | ADR-0011 |
| **PAL**: stateless edge, local Postgres queue + forwarder; edge never writes central DBs | `outbox_events` table + `OutboxRelay`: every fresh ledger posting stages its event in the same transaction as the legs; the relay publishes to Kafka afterwards. Kafka down never blocks a posting. | ADR-0012 |
| Edge: availability + low latency; accounting: accuracy + reliability | Postings commit synchronously in one transaction; only fan-out is async. Delivery is at-least-once with idempotent consumers — exactly-once is never claimed. | ADR-0012 |
| Java monorepo, PostgreSQL as the store | Java 21 / Spring Boot, PostgreSQL 16 as the only system of record. | `docs/architecture.md` |
| Idempotency as a first-class contract | DB-backed `idempotency_keys` (V3): the first response is saved and replays verbatim on a duplicate delivery, Stripe-style. | ADR-0013 |

What was deliberately **not** copied: Adyen's scale (50 rows per
payment, sharded accounting clusters, 50 TB databases), CockroachDB
at the edge, Kafka exactly-once, and "design for 20x" as a sizing
claim. This project is one Postgres database, local-only, with no
scale figures claimed — see
[`docs/real-world-model.md`](docs/real-world-model.md) and the
honest limits in [`docs/architecture.md`](docs/architecture.md).

## Dashboard (what you would see)

There is no screenshot of the running product in this repo. The
dashboard *design* is available as a Figma export — see
[Design](#design) below.
The Grafana dashboard is shipped as importable JSON —
[`monitoring/grafana-dashboard.json`](monitoring/grafana-dashboard.json)
— and shows, once imported: HTTP request rate per endpoint, HTTP p99
latency, JVM heap used, and a Kafka consumer-lag panel (labelled as a
placeholder in the JSON until a lag exporter is wired — see
`CHANGELOG.md`). In the demo walkthrough below, the observable
"dashboard" is the API itself: `GET /api/v1/ledger/verify-chain`
returns `{"valid": true}`, the drift endpoint lists mismatches, and
the dunning endpoint lists the recovery queue.

## Design

The dashboard design lives in Figma. The primary reference is the
**Creative Edition**:

[Portfolio Dashboards — Creative Edition](https://www.figma.com/design/FBEvMPzevFP2onNqQLT1qz)
(fileKey `FBEvMPzevFP2onNqQLT1qz`).

The centledger Creative Edition dashboard is page 03 of that file
(dark premium dashboard with gradient hero, KPI cards, bar chart,
donut, live stream, tenant switcher, and dunning timeline). Its
export is **pending**: the Figma Starter plan hit its MCP tool-call
limit before the PNG could be downloaded. Once the limit resets,
re-export page 03 and add it as
[`docs/designs/figma-creative-centledger.png`](docs/designs/figma-creative-centledger.png);
see [`docs/designs/README.md`](docs/designs/README.md) for the exact
status. The React UI in `frontend/` already follows the Creative
Edition direction (dark premium theme, gradient hero, KPI cards,
charts) without claiming pixel-perfect parity with the Figma frames.

The earlier edition is kept and is the export committed today:
[Portfolio Dashboards — ledgerflow, meterflow, centledger](https://www.figma.com/design/WVL3tofXfwrW1su0IsWdMS)
(fileKey `WVL3tofXfwrW1su0IsWdMS`), exported in
[`docs/designs/figma-centledger.png`](docs/designs/figma-centledger.png)
— the Overview dashboard as desktop and mobile frames. See
[`docs/designs/README.md`](docs/designs/README.md) for what it shows
and how to keep it current.

![centledger dashboard design — Figma export (earlier edition)](docs/designs/figma-centledger.png)

This is a Figma design export, not a screenshot of the running product:
the values in the frames are synthetic demo data, and the live UI is
the Next.js app in `frontend/` described below.

## Web dashboard (Next.js)

In addition to Grafana, there is a web UI in `frontend/` — Next.js 14 /
TypeScript, fetching the Java API and the FastAPI invoice parser:
`/` (tenant overview), `/login` (JWT sign-in), `/subscriptions`
(trials, dunning, create / cancel), `/invoices`, `/ledger`
(hash-chain verification), `/parser` (invoice-parsing review queue),
`/webhooks` (Stripe webhook contract).

```bash
cd frontend && npm install && npm run dev   # http://localhost:3000
# or: docker compose --profile ui up -d dashboard   # http://localhost:3001
```

Auth matches the API: OAuth2/JWT + RBAC. Sign in on `/login` with
the demo issuer (demo-owner / demo-admin / demo-member / demo-reader
— see `SECURITY.md`) or paste a JWT from your IdP; the token refreshes
automatically on 401. The top bar shows the tenant and roles decoded
from the token, and switching tenant means signing in with another
token. Writes need Owner/Admin (TENANT_ADMIN/BILLING_OPS). See
`frontend/README.md` for the honest gaps (no plans list endpoint, no
webhook-events list endpoint, parser review decisions are local to
the tab).

## What it demonstrates

| Senior skill | Where it lives in this repo |
|---|---|
| Event-driven design | Kafka topics + envelope contracts (`docs/event-contracts.md`, `BillingEventPublisher`, `KafkaConfig`); at-least-once delivery with idempotent consumers; **transactional outbox** (`OutboxService`, `OutboxRelay`) — every fresh ledger posting stages its event in the same transaction (ADR-0012, the Adyen PAL pattern) |
| Idempotency | Stripe event-id claim-before-dispatch (`StripeWebhookService`), ledger posting keys (`LedgerService`), usage keys (`UsageMeteringService`); **DB-backed `idempotency_keys` with saved-response replay** (ADR-0013, Flyway V3); Redis fast-path, Postgres unique constraints as the guarantee |
| Double-entry ledger | `LedgerService` (balanced-posting enforcement), `LedgerTemplate` / `LedgerTemplates` (templates verified sum-to-zero for every input, ADR-0011), `Money` (integer cents), `HashChainService` (SHA-256 chain), `LedgerBalanceTest`, `LedgerTemplateTest` |
| Reconciliation | Drift detection (`DriftDetectionService`), invoice→ledger matching (`invoice-parser/app/matcher.py`, exact-match-only), hash-chain verification |
| Multi-tenancy | `tenant_id` on every query + Postgres RLS (`V1__init.sql`), JWT `tenant_id` claim (`TenantFilter`), `TenantIsolationTest` |
| Observability | Actuator + Prometheus metrics, `monitoring/prometheus.yml`, Grafana dashboard JSON, structured logging with correlation/trace ids, OpenTelemetry tracing (Jaeger), alert rules, DLQ + incident runbooks (`docs/runbooks/`) |
| Scalability | Stateless services (Deployment 2 replicas, HPA 2–6, PDB in `k8s/`), HikariCP pool, hot-path indexes, cursor pagination on ledger entries/subscriptions, Redis balance cache (30 s TTL, fail open), chaos-tested failure modes (Kafka/Redis/Postgres down) — `docs/scalability.md`, `docs/reliability.md`, `docs/failure-modes.md`, `docs/chaos-tests.md`, ADR-0009 |
| Security | OAuth2/JWT resource server + RBAC (canonical Owner/Admin/Member/Read-only + legacy TENANT_ADMIN/BILLING_OPS), 15-min access + rotating refresh tokens with reuse detection, logout/session revocation, TOTP MFA (opt-in), audit log, demo issuer local-only; Stripe signature verification, test-mode-only key enforcement (`StripeConfig`), secrets in `.env` (git-ignored) — `SECURITY.md`, ADR-0010 |

## How to run (one command)

```bash
cp .env.example .env        # fill in Stripe TEST keys (test mode only)
docker compose up --build   # postgres, redis, kafka, api, invoice-parser, prometheus, grafana
# API:      http://localhost:8080
# Parser:   http://localhost:8000/docs
# Grafana:  http://localhost:3000  (admin / see .env)
# Health:   curl localhost:8080/actuator/health
```

Server-side parse/match is also available through the API
(`POST /api/v1/invoices/parser/parse/text`, `/parse/csv`, `/match` —
authenticated, `BILLING_OPS` / `TENANT_ADMIN`): the API reads the
caller's own ledger refs and matches against them. When the parser
is down those endpoints return 503; billing is unaffected. Details:
[`docs/service-map.md`](docs/service-map.md), ADR-0007, ADR-0008.
Kubernetes manifests for the API and the parser: [`k8s/`](k8s/) —
local-only for now: `docker compose` is the one-command local demo
path, `k8s/` is the production-ready Kubernetes definition for a
local cluster, and there is no live cloud deployment.

### Configuration (`.env`)

All secrets and environment-specific config come from environment
variables, documented with safe demo defaults in [`.env.example`](.env.example):
Stripe test keys (`STRIPE_TEST_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET` —
test mode only; live keys are refused), database URL / user / password
(`SPRING_DATASOURCE_*`, `POSTGRES_*`, `DATABASE_URL` for the seed
script), Kafka bootstrap servers (`SPRING_KAFKA_BOOTSTRAP_SERVERS`),
Redis host (`SPRING_DATA_REDIS_HOST`), the JWT JWKS URI
(`APP_AUTH_JWK_SET_URI`, legacy `JWT_JWK_SET_URI`) and demo-login
passwords (`DEMO_PASSWORD_DEMO_*`, local demo only), Grafana admin password (`GRAFANA_PASSWORD`), the
parser port (`PARSER_PORT`), and the OTLP endpoint
(`OTEL_EXPORTER_OTLP_ENDPOINT`). The invoice parser itself takes no
secrets (see `invoice-parser/.env.example`); the dashboard takes its
API / parser base URLs from `frontend/.env.local` (copy
`frontend/.env.local.example`).

Seed synthetic demo data (never real customer data):

```bash
psql "$DATABASE_URL" -f scripts/seed.sql
```

## Demo — 2-minute walkthrough

```bash
docker compose up --build -d
./scripts/demo-curls.sh
```

What happens, in order: health checks pass; the parser parses a
synthetic invoice; the API lists subscriptions, creates one on the
`growth` plan, records metered usage (re-running the call does not
double the total — same idempotency key), and verifies the ledger
hash chain. Then open the API docs — Swagger UI at
<http://localhost:8080/swagger-ui.html> (Java API) and
<http://localhost:8000/docs> (parser) — authorize with the demo token
and try an endpoint there; see [API docs](#api-docs-openapi--swagger-ui).

### Sample output (actually observed, 2026-12-10, local parser)

```bash
$ curl -s http://localhost:8000/health
{"status":"ok","service":"centledger-invoice-parser"}

$ curl -s -X POST http://localhost:8000/parse/text \
    -H 'Content-Type: application/json' \
    -d '{"text": "Invoice # INV-2026-0042\nFrom: Acme Supplies Ltd\nDate: 2026-01-15\nTotal: $99.00\n"}'
{"invoice_number":"INV-2026-0042","vendor":"Acme Supplies Ltd","amount_cents":9900,
 "currency":"USD","invoice_date":"2026-01-15","subscription_id":null,"exceptions":[]}
```

### API examples (authenticated — sign in first)

```bash
# Sign in (demo issuer, local only) and keep the token
TOKEN=$(curl -s -X POST http://localhost:8080/auth/demo/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"demo-owner","password":"Demo-Owner-2026!"}' \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')

# Create a subscription (trial: growth plan has a 14-day trial)
curl -X POST localhost:8080/api/v1/subscriptions \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"planCode": "growth"}'
# → {"id":"…","status":"TRIALING","trialEndsAt":"…","currentPeriodEnd":"…"}  (example shape)

# Prorated plan change — returns credit / charge / net due, in cents
curl -X POST localhost:8080/api/v1/subscriptions/<id>/change-plan \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"newPlanCode": "scale"}'
# → {"creditForUnusedOldPlan":{"cents":4950,"currency":"USD"}, …}  (example shape)

# Post a balanced ledger entry; verify the chain
curl -X POST localhost:8080/api/v1/ledger/postings \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"debitAccountId":"<cash>","creditAccountId":"<revenue>","amountCents":9900,
       "memo":"growth plan, Jan","idempotencyKey":"demo-posting-1"}'
curl localhost:8080/api/v1/ledger/verify-chain -H "Authorization: Bearer $TOKEN"
# → {"valid": true}

# Record usage — replays with the same idempotencyKey are stored once
curl -X POST localhost:8080/api/v1/usage \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"subscriptionId":"<id>","metric":"api_calls","quantity":120,"idempotencyKey":"demo-usage-1"}'

# Drift report (supply a Stripe snapshot; empty = no Stripe data supplied)
curl -X POST localhost:8080/api/v1/billing/drift \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{}'
```

Full examples: [`scripts/demo-curls.sh`](scripts/demo-curls.sh).

## API docs (OpenAPI / Swagger UI)

Every endpoint is documented in the OpenAPI 3 spec at
[`docs/openapi.yaml`](docs/openapi.yaml) — 36 operations across
Subscriptions, Ledger, Usage & Billing, Webhooks, the invoice-parser
proxy and the demo auth provider. The spec is hand-maintained and
verified against the code by `scripts/check-openapi.py` (run in CI);
the live spec served by the app is authoritative at runtime.

- Swagger UI (Java API): <http://localhost:8080/swagger-ui.html>
- Machine-readable spec: <http://localhost:8080/v3/api-docs>

Sign in first (`POST /auth/demo/login` as `demo-owner`), then click
**Authorize** in Swagger UI and paste the access token as a Bearer
token — every `/api/v1/**` endpoint takes
`Authorization: Bearer …`; the tenant comes from the token's claim.
Mutating calls accept an `Idempotency-Key` header. The Stripe
webhook (`POST /webhooks/stripe`) is public and HMAC-authenticated
via the `Stripe-Signature` header instead.

The Python invoice parser documents itself: Swagger UI at
<http://localhost:8000/docs>, machine-readable spec at
<http://localhost:8000/openapi.json>, with a committed copy at
[`invoice-parser/openapi.json`](invoice-parser/openapi.json)
(regenerate with `invoice-parser/scripts/generate-parser-openapi.py`;
CI fails if the committed copy is stale). No auth, no stored data —
it parses what it is sent and returns the result.

The queued `ledger-agent` service (not built yet) will follow the
same convention: springdoc-openapi for a Java service (Swagger UI at
`/swagger-ui.html`, live spec at `/v3/api-docs`) or FastAPI's built-in
docs (`/docs`, `/openapi.json`) for a Python one.

## Tests

```bash
./mvnw test                                   # Java unit tests: 197 methods in 35 classes; 192 pass, measured 2026-12-11 (direct javac + JUnit Platform Console Launcher — `mvn` cannot run in this VM, Java TCP is blocked; the 5 failures are all InvoiceParserClientTest, which needs Java loopback HTTP that this VM blocks, and should pass under `mvn test` elsewhere)
./mvnw verify                                 # + Spotless format check + JaCoCo report (target/site/jacoco/)
./mvnw verify -Pintegration                   # + Testcontainers integration tests (*IT, needs Docker)
./mvnw package -DskipTests                    # build the runnable jar without running tests
cd invoice-parser && python -m pytest -q   # Python: parser + matcher (28 passed, measured 2026-12-10)
cd frontend && npm test                    # Vitest — 6 tests, 2 files (measured 2026-12-10)
```

| Suite | What it proves | Status |
|---|---|---|
| `ProrationServiceTest` | Half-period $30→$60 upgrade: $15.00 credit, $30.00 charge, $15.00 net | In repo |
| `LedgerBalanceTest` | Balanced postings only; 100 synthetic postings reconcile to the cent; replay writes nothing new; tampering breaks the chain; template postings write balanced legs; a fresh posting stages exactly one outbox event, a replay stages none | In repo |
| `LedgerTemplateTest` | A non-zero-sum template is rejected (amount on one side only, same amount twice on one side, single leg); every built-in template verifies; proration template balances for arbitrary amounts | In repo |
| `IdempotencyStoreTest` | Second record with same scope+key returns the first row; same key in another scope is separate; unknown key has no saved response | In repo |
| `WebhookResponseReplayTest` | Duplicate Stripe delivery returns `DUPLICATE_SKIPPED` and replays the saved `{"outcome":"PROCESSED"}` response; no second row anywhere | In repo |
| `DunningServiceTest` | Retries at +1d / +3d / +7d, then UNPAID; recovery restores ACTIVE | In repo |
| `TenantIsolationTest` | Cross-tenant lookup returns empty even with a known id | In repo |
| `WebhookIdempotencyTest` | Duplicate event id never re-processes; paid invoice not re-applied | In repo |
| Parser tests (`test_parser.py`, `test_parser_edge_cases.py`, `test_service_endpoints.py`) | Field extraction, exceptions-not-guesses, exact matching, HTTP endpoints | **28 passed (measured 2026-12-10)** |

**Honest status:** the Python tests were run here and pass (28 passed,
2026-12-10). The Java tests could **not** be run in this environment (no JDK/Maven/Docker
available), and CI has not run yet (the repo has not been pushed
anywhere). Do not claim "CI passing" until a CI run exists — see
[`docs/load-test-results.md`](docs/load-test-results.md).

API contract and data model: [`docs/openapi.yaml`](docs/openapi.yaml)
(live spec at `/v3/api-docs`, UI at `/swagger-ui.html`) and
[`docs/data-model.md`](docs/data-model.md). One-command workflow:
[`Makefile`](Makefile) (`make up`, `make test`, `make lint`,
`make demo`). The quality gates (format, coverage, static analysis)
are listed in [`CONTRIBUTING.md`](CONTRIBUTING.md).

## Static analysis (SonarQube / SonarCloud)

SonarQube / SonarCloud is configured (see [`docs/SONAR.md`](docs/SONAR.md)); the quality-gate badge will be added once the first scan passes green.

Static analysis runs on every PR (the `sonar` CI job): build + tests +
JaCoCo coverage first, then one repo-wide SonarCloud scan (Java +
TypeScript, Python), and the job fails
when the quality gate is red (once the `SONAR_TOKEN` secret is set; until then the job skips gracefully — see [`docs/SONAR.md`](docs/SONAR.md)). The gate is the Sonar default ("Sonar
way"): no new bugs, no new vulnerabilities, no new security hotspots
left unreviewed, no new code smells above the default threshold, and
coverage on new code. It is not weakened anywhere. No scan has run yet, so no quality-gate badge is shown — see
[`docs/SONAR.md`](docs/SONAR.md) for the 2-minute setup, local runs,
and what was fixed / reviewed in the first pass.

```bash
# Local SonarQube (Docker Compose profile "sonar", dashboard http://localhost:9000):
scripts/sonar-local.sh
# Java-only scan by hand (needs SONAR_TOKEN in .env):
./mvnw verify sonar:sonar -Dsonar.host.url=http://localhost:9000 -Dsonar.token="$SONAR_TOKEN"
```

## Performance notes (measured only)

- **Invoice-parser, measured 2026-12-10** (`load-tests/measure-parser.py`,
  sequential client, single uvicorn worker, localhost, n=500):
  mean **1.0 ms**, median 0.9 ms, p90 1.2 ms, **p99 1.5 ms**, max 33.3 ms
  (first-request warm-up), ~1,023 req/s. A second run (n=200) gave
  mean 1.4 ms, p99 7.5 ms. Full method + hardware:
  [`docs/load-test-results.md`](docs/load-test-results.md).
- **Java API: not yet measured.** No latency or throughput figure is
  quoted for the API. Targets (not results): webhook and ledger
  posting p99 < 300 ms locally. Reproduce with
  [`load-tests/k6-webhook.js`](load-tests/k6-webhook.js) and record
  the run in `docs/load-test-results.md` — see
  [`docs/load-test-notes.md`](docs/load-test-notes.md).

## Repository layout

```
centledger/
  pom.xml / Dockerfile / docker-compose.yml
  src/main/java/com/centledger/   config · model · repository · service · web · security
  src/main/resources/             application.yml, db/migration/V1__init.sql (schema + RLS),
                                  V2__outbox_and_indexes.sql, V3__idempotency_keys.sql
  src/test/java/com/centledger/   proration · ledger · dunning · tenant isolation · webhooks
  invoice-parser/                 FastAPI service + tests + synthetic CSV
  docs/                           architecture.md · event-contracts.md · load-test-*.md
    adr/0001-0013                 multi-tenancy · ledger · webhooks · parser · kafka/outbox · observability
                                  · templates · PAL outbox · db idempotency replay
    real-world-model.md           what is modelled on Adyen/Stripe, exact sources, what was not copied
    runbooks/                     dlq-replay.md · incident.md
  monitoring/                     prometheus.yml · grafana-dashboard.json
  load-tests/                     k6-webhook.js · measure-parser.py
  scripts/                        seed.sql (synthetic) · demo-curls.sh
  .github/workflows/ci.yml        Java 21 + Python tests (Postgres + Redis services)
  PORTFOLIO.md  REVIEW.md  CHANGELOG.md  LICENSE (Proprietary — all rights reserved)
```

How this repo differs from its siblings: **ledgerflow** is the
event-driven billing/subscription platform with a reconciliation
engine + Next.js dashboard; **meterflow** is real-time usage
metering; **centledger** is the multi-tenant Stripe SaaS billing
ledger with invoice parsing. See [`PORTFOLIO.md`](PORTFOLIO.md).

## Security

OAuth2/JWT + RBAC (canonical Owner/Admin/Member/Read-only + legacy
TENANT_ADMIN/BILLING_OPS), 15-minute access tokens, rotating refresh
tokens with reuse detection, logout/session revocation, TOTP MFA
(opt-in), audit log — behind a local demo issuer (a real IdP replaces
it by configuration) — plus tenant isolation enforced twice
(application scoping and Postgres RLS), Stripe webhook signature
verification with replay and out-of-order protection, integer-cents
money, parameterized queries only, and a hash-chained audit trail.
Full threat model, endpoint × role matrix, token lifecycle and honest
gaps (no rate limiting on business APIs yet):
[`SECURITY.md`](SECURITY.md). No security certifications are claimed
and no production audit has been performed.

## Reviewing this project

Read [`REVIEW.md`](REVIEW.md) — or start with these 3 files:

1. `src/main/java/com/centledger/service/StripeWebhookService.java` — idempotency core
2. `src/main/java/com/centledger/service/LedgerService.java` (+ `LedgerTemplate.java`, `LedgerTemplates.java`, `LedgerBalanceTest`, `LedgerTemplateTest`) — the ledger
3. `docs/adr/0011-double-entry-templates.md`, `docs/adr/0012-pal-style-outbox.md`, `docs/adr/0013-db-idempotency-replay.md` — why the Adyen patterns were chosen and what was not copied

Then probe: why claim the webhook event id before dispatching? Why
isn't Redis the idempotency store? What would you change first in
production? (Answers are in the ADRs and `CHANGELOG.md` roadmap.)

## Changelog / roadmap

See [`CHANGELOG.md`](CHANGELOG.md) — initial release 2026-12-09,
with a roadmap led by the transactional outbox, a Java API load run,
and a Stripe test-mode end-to-end test. There is no earlier history:
this project was built in December 2026.

## Do not copy

This is Mohammed Nawaz's personal portfolio work. It is **not
licensed for reuse**: no part of this repository may be copied,
reproduced, distributed, or used without his written permission.
Crediting an idea is not copying code — the inspiration credit below
does not grant anyone a licence to copy this code.

Inspiration is credited where it applies: this project was inspired
by Gopal Sabhadiya's publicly described FinTech ledger / Stripe SaaS
billing work. That credit is for the idea only; there is no
affiliation, no fork, and no copied code.

## License

Copyright (c) 2026 Mohammed Nawaz. All rights reserved. Proprietary
— see [`LICENSE`](LICENSE). This is not open-source software.
