# Changelog

All dates are December 2026, when this project was built. There is no
earlier history — centledger is a new project, and this changelog
starts here.

## [Unreleased]

### Adyen-modelled architecture (2026-12-11)

Modelled on Adyen's published architecture (see
`docs/real-world-model.md` for the exact source posts). Original
code throughout; no Adyen code copied, no affiliation.

- Double-entry templates (ADR-0011): `LedgerTemplate` verifies
  symbolically that every template sums to zero for every
  combination of input amounts; `LedgerTemplates` is verified at
  class-load time; `LedgerService.postWithTemplate` is the posting
  path and the controller routes through `two_leg_posting`.
  `LedgerTemplateTest` proves a non-zero-sum template is rejected.
- PAL-style outbox, wired (ADR-0012): `LedgerService.post` now
  stages a `ledger.posting.created` event in the same transaction
  as the legs — the outbox finally has a producer. "Exactly-once"
  wording removed from `docs/branching.md` and
  `docs/chaos-tests.md` (at-least-once + idempotent consumers).
- DB-backed idempotency with saved-response replay (ADR-0013):
  Flyway V3 `idempotency_keys` table, `IdempotencyStore`, webhook
  duplicates replay the saved `{"outcome":"PROCESSED"}` body;
  failures are never replayed as successes. `IdempotencyStore.record`
  looks the key up before inserting; a concurrent-race loser cannot
  recover in the same transaction (the session is unusable after a
  failed flush), so its transaction rolls back and the retry — for
  webhooks, Stripe's redelivery — finds the winner's row.
- Repositories were nested interfaces in a `Repositories` holder
  class, which Spring Data silently ignores (`considerNestedRepositories`
  defaults to false): no repository bean was ever created and the
  application context could not start. Split into ten top-level
  repository interfaces; also fixed the `@Query` methods that used
  named parameters without `@Param` (`balanceCents`, `totalQuantity`)
  and the `@WebMvcTest` slices that were missing `JwtEncoder` /
  `AuditLogService` beans, the malformed `Bearer <redacted>` test
  tokens, and the `JwtException` stubs (a real decoder throws
  `BadJwtException`). Tests now run: 197 Java tests, see README.
- Docs: `docs/architecture.md` rewritten around the Adyen model,
  ADRs 0011–0013, `docs/real-world-model.md` (exact Adyen/Stripe
  sources, what was not copied), `docs/data-model.md` updated
  (V3 table, invariant 7), README "How this maps to Adyen" section.

### Quality pass — exceptional-engineer bar (2026-12-10)

- Fixed `docker-compose.yml`: the `dashboard` service was indented
  under top-level `volumes:`, so it parsed as a volume, not a service
  — `docker compose --profile ui up dashboard` could not work.
  Verified with a YAML parse (service now listed, volumes clean).
- Added `docs/openapi.yaml` (17 paths, verified against the
  controllers, incl. the invoice-parser proxy endpoints) + springdoc
  dependency and `OpenApiConfig`, so the live spec is served at
  `/v3/api-docs` (UI at `/swagger-ui.html`); the two doc endpoints
  are permitAll in `SecurityConfig` (they describe the surface; the
  endpoints still need a JWT).
- Added `docs/data-model.md` (tables, RLS policies, and the six
  invariants, derived from the Flyway migrations V1–V2).
- Removed dead code: `TenantRepository` (defined in
  `Repositories.java`, zero references — tenants resolve from the JWT
  claim, not JPA). The `Tenant` entity itself stays as the domain model.
- Grafana dashboard: the Kafka consumer-lag panel was a labelled
  placeholder for a metric that does not exist (this service has no
  Kafka consumers yet). Replaced with a real panel over the outbox
  relay-lag gauge (`centledger_outbox_unpublished`); ADR-0006 and
  `docs/architecture.md` updated to match.
- Invoice parser: fixed all 5 Ruff findings (4 `re.I` → `re.IGNORECASE`,
  1 `endswith` tuple, applied by hand), formatted with Ruff, and added
  `pyproject.toml` (Ruff + pytest config) and `requirements-dev.txt`
  (pinned `ruff==0.17.6`). Measured in this VM: `ruff check` clean,
  `ruff format --check` clean, **28 pytest tests passed**.
- Added `Makefile` (`make up`, `make test`, `make lint`, `make demo`,
  `make seed`, `make test-parser`, `make lint-parser`); `./mvnw`
  wrapper (Maven 3.9.9, SHA-512-verified download) is now the pinned
  build entry point in CI and the Makefile.
- Frontend: added `.eslintrc.json`, `.prettierrc.json`, ESLint +
  Prettier devDeps. `next lint` previously dropped into an interactive
  prompt (no config, no eslint installed) and could not run in CI, and
  failed on two unescaped apostrophes in JSX text (fixed with
  `&rsquo;`). Now: lint clean, format clean, typecheck clean,
  Vitest 6/6, `next build` clean.
- CI: added the missing frontend job (lint, format check, typecheck,
  test, build, npm audit); added Ruff check + format check to the
  python job; JaCoCo reports upload on every run.
- README: CI badge is now an honest "pending first push" placeholder
  (the repo has not been pushed; the live badge comes with the first
  CI run); parser test row corrected to 28 passed.
- Verification status: Java/Maven/Docker were not available in the
  build VM, so no Java test or coverage number is claimed — JaCoCo
  reports are wired into CI and the first CI run is the proof. One
  test-only warning remains: Starlette deprecates `httpx` with
  `starlette.testclient` (use `httpx2`); it does not affect the service.

### Authentication strengthened — demo issuer, refresh rotation, canonical roles (2026-12-10)

- Demo issuer (ADR-0010, `SECURITY.md`): the API now issues its own
  tokens for local development — ephemeral RSA key,
  `/.well-known/jwks.json`, 15-min access tokens, rotating refresh
  tokens with reuse detection (replay revokes the whole family),
  logout/session revocation, bcrypt demo passwords from env vars,
  5-failure/15-min lockout (423) + 30/min per-IP auth rate limit,
  TOTP MFA (opt-in), OIDC config interface, Owner-only invitations,
  audit log. Demo issuer local-only; a real IdP replaces it by
  configuration. No production IdP, MFA enforcement, live
  breached-password check, or CAPTCHA is claimed.
- Canonical roles OWNER/ADMIN/MEMBER/READ_ONLY alongside the legacy
  TENANT_ADMIN/BILLING_OPS (dual mapping in `security/Roles.java`;
  new tokens carry canonical names). All write `@PreAuthorize`
  expressions list both.
- `POST /api/v1/billing/drift` was unguarded — now Owner/Admin only.
  A token without a `tenant_id` claim on `/api/v1/**` now gets 403
  from `TenantFilter` (was 409 from the service layer).
- `SecurityConfig` now validates issuer + audience + expiry + logout
  denylist, sets security headers + CORS, and returns JSON 401/403
  with audit. Stripe webhook stays permitAll (HMAC is its auth).
- 37 new security tests + 3 new/changed in `SecurityFilterChainTest`
  (see `SECURITY.md` for the list). Written in a VM without
  Java/Maven; `mvn test` is still required before claiming a green
  build.
- Dashboard: `/login` gains demo login + MFA step (paste-a-JWT kept
  as a fallback), token refresh on 401; demo script mints its token
  via login. `docs/security.md` is now an identical copy of
  `SECURITY.md`.

### Static analysis — SonarQube / SonarCloud (2026-12-10)

- `sonar-maven-plugin` (3.11.0.4183) + `sonar.*` properties in `pom.xml`
  (`projectKey Nawazmohammed313_centledger`, local `sonar.host.url` default, JaCoCo XML
  coverage path, exclusions for generated code / `node_modules` / `target`).
- `sonar-project.properties` for the repo-wide scanner run (Java +
  TypeScript, Python), and a CI `sonar` job
  (SonarCloud scan action) that runs build + tests + JaCoCo first, then
  the scan, and fails when the default Sonar quality gate is red.
- Local SonarQube option: `sonarqube` service in `docker-compose.yml`
  (opt-in `sonar` profile, dashboard `http://localhost:9000`),
  `SONAR_TOKEN` / `SONAR_HOST_URL` in `.env.example` (token via `.env` /
  CI secret only, never committed), `scripts/sonar-local.sh`, and
  `docs/SONAR.md`.
- Findings fixed by inspection in this pass: Extracted `CursorPage.resolve(cursor)`: the two cursor-paginated controllers duplicated the same missing/blank/malformed cursor block. Deduped the invoice-parser endpoints around one `_counted(endpoint, func)` metrics helper.
- Verification status: no Sonar scan has been run yet (no JVM/Maven,
  Docker, or Sonar server in the build environment), so the first real
  scan — local or CI — is still the proof. See `docs/SONAR.md`.

## [0.1.0] — 2026-12-09

Initial release. Original code; synthetic data only.

### Scalability, reliability, observability (added 2026-12-10, still v0.1.0 — no version bump)

- ADR-0009 + `docs/scalability.md`, `docs/reliability.md`,
  `docs/failure-modes.md`, `docs/alerts.md`, `docs/chaos-tests.md`,
  `docs/roadmap.md`: stateless horizontal scaling (Deployment 2
  replicas, HPA 2–6, PDB in `k8s/`), HikariCP pool, Flyway V2
  hot-path indexes, cursor pagination (`platform.CursorPage`) on
  ledger entries/subscriptions, Redis ledger-balance cache (30 s TTL,
  eager invalidation on posting, tenant-scoped keys, fail open),
  Kafka billing topics 3 partitions keyed by tenant, bounded async
  executor (CallerRunsPolicy).
- **Transactional outbox implemented — ADR-0005 gap closed:**
  `BillingEventPublisher` now stages into `outbox_events` in the
  same transaction as the business write; `OutboxRelay` (`@Scheduled`,
  batch 100, `FOR UPDATE SKIP LOCKED`) publishes via
  `OutboxKafkaPublisher` (Resilience4j breaker, bounded retries with
  full jitter). The dual-write window is gone; a stuck relay is
  visible in the outbox-lag gauge, `OutboxHealthIndicator`, and the
  `CentledgerOutboxLagHigh` alert. RLS deliberately not on
  `outbox_events` (relay reads across tenants; ids/amounts only).
- Reliability: `RetryPolicies` full-jitter backoff, timeouts
  everywhere, graceful shutdown (30 s), liveness/readiness probes +
  outbox health indicator, Flyway V2, backup/PITR/Patroni failover
  notes (documented, not implemented — local stack is single
  Postgres).
- Observability: `logback-spring.xml` structured logging with
  correlation/trace/span ids, `CorrelationIdFilter`,
  `CentledgerMetrics` (webhooks by type + outcome, outbox
  counters/gauges), Prometheus registry (was missing from the pom —
  `/actuator/prometheus` now works), OpenTelemetry tracing + Jaeger,
  `monitoring/alert-rules.yml` `centledger-reliability` group
  (6 rules), `monitoring/grafana-scalability-dashboard.json`
  (8 panels), new `docs/observability.md`.
- Load test `load-tests/k6-webhook.js` rewritten (unsigned-webhook
  400 check, ledger/subscription cursor-page walks, readiness check,
  JWT handling); chaos script `scripts/chaos-test.sh`
  (Kafka/Redis/Postgres down). Neither has been run in this
  environment — targets only, no results claimed.
- New tests: `RetryPoliciesTest`, `CursorPageTest`,
  `CorrelationIdFilterTest`, `CircuitBreakerTest`,
  `OutboxServiceTest`, `OutboxRelayTest`, `LedgerBalanceCacheTest`,
  `OutboxEventTest`. Written, not run here (no Java/Maven in this
  environment).

### Microservices where they add value (added 2026-12-10, still v0.1.0 — no version bump)

- `docs/service-map.md` + ADR-0007: the service map and the boundary
  decision. Two backend services + dashboard. The parser is a service
  (ADR-0004, already split); the ledger stays a module in the API,
  with a named extraction path (outbox → `ledger-service`) and its
  trigger. No API gateway is wired (documented as a future step, not
  faked). The parser's statelessness is why it has no database — a
  second Postgres for it would be a second system of record.
- ADR-0008 + `InvoiceParserClient`: the API can now parse and match
  server-side, against the real ledger — `POST
  /api/v1/invoices/parser/parse/text`, `/parse/csv`, `/match`
  (authenticated, `BILLING_OPS` / `TENANT_ADMIN`; match is scoped to
  the JWT tenant's invoices). The client has 1 s connect / 5 s read
  timeouts, max 2 retries (5xx / I-O only), and a dependency-free
  circuit breaker (5 failures / 30 s open). Parser down returns 503;
  billing never blocks on the parser. New tests:
  `ServiceCircuitBreakerTest`, `InvoiceParserClientTest` (real local
  HTTP server), `InvoiceParserControllerTest` (real security filter
  chain: 401 unauthenticated, 403 READ_ONLY, tenant-scoped match).
- Parser hardening: `/health/ready` (readiness, distinct from
  liveness), `/metrics` (hand-rolled Prometheus exposition, no new
  dependency), and a 1,000,000-character input limit enforced with
  413 on both sides (client + parser). New tests:
  `tests/test_service_endpoints.py` — parser tests now 28 passed
  (`pytest tests/`, run in this VM).
- Compose: healthchecks for the API and the parser, Prometheus
  scrape job for the parser, resource limits, and the missing
  `monitoring/alert-rules.yml` the Prometheus config already
  referenced (parser-down + parser-errors alerts). K8s manifests:
  `k8s/parser.yaml` (parser Deployment + Service + PDB) alongside
  the existing API manifests; `kustomization.yaml` now lists all
  of them. Note: an earlier draft of this work duplicated the API
  Deployment in a `manifests.yaml`; it was removed and the parser
  kept as the only additive file.
- Java tests for the above were written in a VM without Java/Maven and
  have not been run yet — `mvn test` is still required before claiming
  a green build.

### Edge cases (added 2026-12-10, still v0.1.0 — no version bump)

- See `EDGE_CASES.md` for the full table. Highlights: partial-payment
  handling in Stripe webhooks (no PAID on a partial, currency-mismatch
  rejection, zero-amount invoices); out-of-order staleness as a
  testable helper; unknown Stripe statuses now fail loudly instead of
  guessing `PAST_DUE`; per-invoice dunning dedup and idempotent
  recovery; ledger leg validation, multi-currency postings, and
  reversals; proration at period start, leap February, DST-spanning
  periods, and cancellation credit; null-snapshot drift handling;
  usage-metering key validation; invoice-parser negatives, invalid
  dates, BOM/malformed/huge CSVs, currency-mismatch reasons, and
  duplicate-invoice matching.
- Python parser tests were run: 21 passed (`pytest tests/`).
  Java tests for the above were written in a VM without Java/Maven and
  have not been run yet — `mvn test` is still required before claiming
  a green build.

### Security (added 2026-12-10, still v0.1.0 — no version bump)

- `SECURITY.md`: threat model, auth/RBAC, tenant isolation, webhook
  verification, audit trail, secrets, scanning, disclosure note.
- Fixed: RBAC role mapping. Spring Security's default JWT converter
  only reads the `scope` claim, so the `@PreAuthorize` role checks
  could never match a real token. `SecurityConfig` now maps the JWT
  `roles` claim to `ROLE_*` authorities; covered by
  `SecurityFilterChainTest` (401 unauthenticated, 403 READ_ONLY write,
  tenant scoping from the claim).
- Added `StripeWebhookSignatureTest` (invalid/tampered/wrong-secret
  signatures rejected, replay skipped — offline HMAC) and
  `SqlInjectionParameterizationTest` (injection payloads match nothing).
- Dependency scanning in CI: dependency-review on PRs, Dependabot
  (Maven + pip), `pip-audit` on the invoice-parser. Fixed real
  findings: `pytest 8.3.4` and `starlette 0.41.3` had known
  vulnerabilities — bumped to `pytest 9.0.3`, `fastapi 0.166.0`,
  re-verified clean with `pip-audit` and the parser suite green.
- Honest gap recorded: no rate limiting yet (roadmap, `SECURITY.md`).

### Added

- Multi-tenant SaaS billing API (Java 21, Spring Boot 3): plans,
  trials, prorated plan changes, cancellation, usage metering.
- Double-entry ledger: integer cents, balanced-posting enforcement,
  append-only entries, SHA-256 hash-chained audit trail, chain
  verification endpoint.
- Idempotent Stripe webhooks (test mode only): signature verification,
  claim-the-event-id dedup, duplicate/out-of-order handling, drift
  detection, dunning (+1d / +3d / +7d, then UNPAID; recovery to ACTIVE).
- Tenant isolation: `tenant_id` on every query + Postgres RLS.
- OAuth2/JWT + RBAC (`TENANT_ADMIN`, `BILLING_OPS`, `READ_ONLY`).
- Kafka billing events with documented contracts
  (`docs/event-contracts.md`).
- Invoice-parser service (Python/FastAPI): deterministic parsing,
  exact-only matching, exceptions for human review.
- Docker Compose stack (Postgres, Redis, Kafka, API, parser,
  Prometheus, Grafana), Dockerfiles, GitHub Actions CI.
- Tests: proration, ledger balance / hash chain / idempotency replay,
  dunning schedule, tenant isolation, webhook dedup (Java); parser +
  matcher (Python, 6 tests).
- Docs: C4 architecture, ADRs 0001–0006, DLQ replay + incident
  runbooks, load-test method + measured parser results.
- `PORTFOLIO.md` and `REVIEW.md`.

### Measured (not claimed)

- Invoice-parser `POST /parse/text`: n=500, mean 1.0 ms, p99 1.5 ms,
  ~1,023 req/s sequential, local, 2026-12-10 — see
  `docs/load-test-results.md`.
- Parser tests: 6 passed in 0.02 s.

### Not yet done (honest status)

- Java tests have not been run locally (no JDK/Maven in the build
  environment) and CI has not run (repo not pushed). See
  `docs/load-test-results.md`.
- No Java API load run yet; k6 script provided, targets listed in
  `docs/load-test-notes.md`.

## Roadmap

1. **Transactional outbox** for Kafka publishing (ADR-0005) — remove
   the Postgres/Kafka dual-write window.
2. **Java API load run** with the k6 script; record results in
   `docs/load-test-results.md` before quoting any API latency.
3. **Materialised account balances** if ledger volume grows (ADR-0002).
4. **Stripe test-mode end-to-end test** with signed webhooks via the
   Stripe CLI, in CI.
5. **Next.js dashboard** reading the existing API (ledger balances,
   drift report, dunning queue) — no new backend needed.
6. **Kafka lag exporter** wired to the Grafana dashboard's lag panel.
