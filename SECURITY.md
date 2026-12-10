# Security — centledger

> Implemented in this codebase, tested in-repo. No security
> certifications are claimed (no SOC 2, no PCI-DSS), no production
> audit has been performed, and this is a portfolio project, not a
> production system. What follows is what the code actually does.

## Threat model

centledger is a multi-tenant billing ledger that takes money-adjacent
input (Stripe webhooks) and stores other tenants' money data in the
same tables. The threats it is built against, in priority order:

1. **Cross-tenant data leakage** — one tenant reading or mutating
   another tenant's subscriptions, invoices, ledger or usage.
2. **Forged webhooks** — an attacker posting fake Stripe events to
   mark invoices paid or cancel subscriptions.
3. **Replay / duplicate delivery** — Stripe (and any retrying client)
   delivering the same event twice, double-applying a payment.
4. **Stale / out-of-order events** — an old event overwriting a newer
   subscription state.
5. **Privilege escalation** — a read-only caller performing writes.
6. **Injection** — hostile strings in API input reaching SQL.
7. **Secret leakage** — a live Stripe key or credential committed,
   logged or shipped in an image.
8. **Dependency vulnerabilities** — a known CVE in a library the
   service runs.

Out of scope for this codebase: DDoS defence, WAF rules, and TLS
termination — those belong to the deployment platform, and the README
says to run this behind HTTPS.

## Authentication — OAuth2/JWT (implemented)

The API is a stateless OAuth2 JWT resource server
(`security/SecurityConfig.java`): every `/api/v1/**` request must
carry a Bearer JWT; `/actuator/health` and `/actuator/info` are the
only unauthenticated endpoints, and anything else is denied.
Sessions are disabled (`SessionCreationPolicy.STATELESS`); there are
no cookies and no server-side session to hijack.

- **Issuer trust:** tokens are validated against the identity
  provider's JWKS (`app.auth.jwk-set-uri`, set via `APP_AUTH_JWK_SET_URI`
  in `.env`). The `JwtDecoder` validates, in order: signature via JWKS,
  issuer, audience, expiry with a 60-second clock skew, then the logout
  denylist on the token's `jti`. One generic 401 is returned for a
  missing, expired, badly signed, wrong-issuer, wrong-audience or
  revoked token — the response never says which check failed.
- **Demo issuer (local demo only — NOT a production IdP):** for local
  development the app ships a demo issuer (`security/DemoKeyService`,
  `security/DemoTokenService`): an ephemeral RSA-2048 keypair generated
  per process start, never persisted, committed or logged — restarting
  the app invalidates every token. Public key at
  `GET /.well-known/jwks.json`. Access tokens are 15 minutes, RS256,
  claims `iss`, `aud`, `sub`, `tenant_id`, `roles`, `jti`, `iat`, `exp`.
  A real IdP replaces it by configuration only (`app.auth.jwk-set-uri`
  + issuer/audience, `app.auth.demo-enabled=false`).
- **Demo login (local demo only):** `POST /auth/demo/login` with
  username + password returns an access token + refresh token. Demo
  passwords come from environment variables (one per user, e.g.
  `DEMO_PASSWORD_DEMO_OWNER`), are policy-checked at startup (≥12
  chars, upper, lower, digit, symbol) and bcrypt-hashed in memory —
  never stored or logged in plaintext. Tenant and roles come from the
  user record, never from the request. A wrong password and an unknown
  username give the identical 401 (no user enumeration). 5 failed
  logins per username lock the account for 15 minutes (further attempts
  get 423); mutating `/auth/**` requests are rate-limited per IP to
  30/min (429 + `Retry-After`).
- **Refresh tokens — rotation + reuse detection:** `POST /auth/demo/refresh`
  exchanges a refresh token for a new pair. Refresh tokens are opaque
  256-bit random values; only their SHA-256 hash is stored, 7-day TTL,
  single-use rotation, one family = one device/session. **Replaying an
  already-rotated token is treated as theft: the whole family is
  revoked** and an audit event is written. `POST /auth/logout`
  denylists the access token's `jti` until expiry and revokes the
  refresh token; `POST /auth/logout-all` revokes all families for the
  user. Sessions are listable and revocable: `GET /auth/sessions`,
  `DELETE /auth/sessions/{familyId}`.
- **MFA / TOTP (implemented, opt-in):** real RFC 6238 TOTP
  (`security/TotpService`: SHA-1, 6 digits, 30-second steps, ±1 step
  window, constant-time compare). Enrol (`POST /auth/demo/mfa/enroll`),
  verify, and a challenge flow (`{mfaRequired: true, challengeToken}`
  on login, then `POST /auth/demo/mfa/challenge`). Per-user opt-in;
  **MFA enforcement for Owner/Admin is a named production gap, not claimed.**
- **SSO / OIDC (interface only):** the API is a resource server — it
  runs no browser login flow and stores no client secret.
  `GET /auth/oidc/config` publishes the configured provider or reports
  that none is configured. **No live Google/GitHub SSO exists or is claimed.**
- **Tenant binding:** the JWT must carry a `tenant_id` claim. `TenantFilter`
  copies it into `TenantContext` (ThreadLocal, cleared in a `finally`
  block) and every service call requires it — a token without a tenant
  claim is rejected by the filter with 403 (authenticated, but
  authorised for nothing). The tenant is never taken from a URL, header
  or body parameter, so a caller cannot ask for another tenant's data.

| User | Password (local demo default) | Role | Tenant |
|---|---|---|---|
| `demo-owner` | `Demo-Owner-2026!` | OWNER | acme-demo (`11111111-…`) |
| `demo-admin` | `Demo-Admin-2026!` | ADMIN | acme-demo (`11111111-…`) |
| `demo-member` | `Demo-Member-2026!` | MEMBER | globex-demo (`22222222-…`) |
| `demo-reader` | `Demo-Reader-2026!` | READ_ONLY | acme-demo (`11111111-…`) |

demo-member is deliberately on globex-demo so cross-tenant behaviour is
visible: its token cannot see acme-demo data.

### Token lifecycle

```
            ┌─────────────┐  username+password   ┌──────────────┐
            │ demo login  │ ───────────────────▶ │ access token │
            │ /auth/demo  │                      │  15 min RS256│
            │  /login     │                      └──────┬───────┘
            └─────────────┘                             │
                   │  refresh token (opaque,            │ Bearer on
                   │  hashed, 7d, single-use)          │ every call
                   ▼                                     ▼
            ┌──────────────┐                      ┌──────────────┐
            │ /auth/demo   │  rotation: old dies │  resource    │
            │  /refresh    │ ───────────────────▶ │  server      │
            └──────────────┘  replay = family    │  validates   │
                   │          revoked (theft)     │  + RBAC +    │
                   ▼                              │  RLS         │
            ┌──────────────┐                      └──────────────┘
            │ /auth/logout │  jti denylisted
            │ /logout-all  │  until expiry
            └──────────────┘
```

Tested: `web/SecurityFilterChainTest` — unauthenticated requests get
401, expired/invalid tokens get 401, a token without a tenant claim
gets 403, a wrong-tenant subscription id gets 404; `security/DemoTokenServiceTest`,
`security/AuthControllerTest`, `security/RefreshTokenStoreTest` (see
Security tests below).

## RBAC — Owner / Admin / Member / Read-only (implemented)

Roles are carried in the JWT's `roles` claim (array of strings).
**Canonical names are OWNER / ADMIN / MEMBER / READ_ONLY**; the
legacy names `TENANT_ADMIN` and `BILLING_OPS` are still honoured
(`security/Roles.java` maps `TENANT_ADMIN` → OWNER and
`BILLING_OPS` → ADMIN, granting both the canonical and the legacy
authority, so old tokens keep working) and the controller
expressions list both. New tokens should carry the canonical names.
`SecurityConfig` maps the claim to `ROLE_*` authorities with a
`JwtAuthenticationConverter`; writes are guarded by
`@PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN',
'BILLING_OPS')")` on the subscription, usage/billing, ledger and
invoice-parser controllers, and reads accept any authenticated role
(least privilege: a read-only caller can never mutate billing
state). A token with no recognised role authenticates but is
authorised for nothing (deny by default).

> Why the converter exists: Spring Security's default converter only
> reads the `scope` claim (as `SCOPE_*` authorities), so a plain
> `hasAnyRole(...)` setup with no converter would deny every write.
> The converter is the fix, and the test proves the mapping works.

### Endpoint × role matrix

| Endpoint | OWNER / TENANT_ADMIN | ADMIN / BILLING_OPS | MEMBER | READ_ONLY |
|---|:---:|:---:|:---:|:---:|
| `POST /api/v1/subscriptions` (create) | ✅ | ✅ | ❌ | ❌ |
| `POST /api/v1/subscriptions/{id}/change-plan` | ✅ | ✅ | ❌ | ❌ |
| `POST /api/v1/subscriptions/{id}/cancel` | ✅ | ✅ | ❌ | ❌ |
| `POST /api/v1/usage` (record) | ✅ | ✅ | ❌ | ❌ |
| `POST /api/v1/billing/drift` | ✅ | ✅ | ❌ | ❌ |
| `POST /api/v1/ledger/postings` | ✅ | ✅ | ❌ | ❌ |
| `POST /api/v1/invoices/parser/parse/*` + `/match` | ✅ | ✅ | ❌ | ❌ |
| Reads (`GET` subscriptions, invoices, ledger, usage totals, dunning) | ✅ | ✅ | ✅ | ✅ |
| `POST /auth/admin/invitations` | ✅ | ❌ | ❌ | ❌ |
| `GET /auth/admin/audit` | ✅ | ✅ | ❌ | ❌ |
| Sessions / logout / logout-all | ✅ (own) | ✅ (own) | ✅ (own) | ✅ (own) |

Every ✅ above additionally requires the token's tenant (RLS +
application scoping, next section); ❌ is a 403 for an authenticated
caller, 401 without a token. `POST /api/v1/billing/drift` was
previously unguarded — it is now OWNER/ADMIN only (ADR-0010).

**Status-code policy (no existence leak):** unauthenticated → 401;
authenticated but unauthorised (wrong role) → 403; a token without
a tenant claim on `/api/v1/**` → 403; a resource id belonging to
another tenant → 404, indistinguishable from not-found.

**Invitations (demo):** Owner-only `POST /auth/admin/invitations`
— a 48-hour single-use token naming username/tenant/roles, returned
to the inviter (no mail sender in the demo — production emails it).
Accept via `POST /auth/demo/accept-invitation` with a policy-checked
password.

Tested: `web/SecurityFilterChainTest` — `READ_ONLY` gets 403 on a
write, `BILLING_OPS` and canonical `OWNER` get 201, and the tenant
used by the write is the claim tenant; `security/AuthMatrixTest`
(drift + ledger postings + usage record across all four roles).

## Multi-tenant isolation — two layers (implemented)

1. **Application scoping:** every repository method is tenant-scoped
   (`findByIdAndTenantId`, `findAllByTenantId`, …). A lookup for
   another tenant's id returns empty — indistinguishable from "not
   found", so existence is not leaked.
2. **Postgres row-level security:** `V1__init.sql` enables RLS on
   subscriptions, ledger accounts/entries, invoices, usage records and
   dunning attempts, with a `tenant_isolation` policy per table
   requiring `app.current_tenant` to match the row's `tenant_id`.
   Even a bug in layer 1 cannot leak rows at the database.

Tested: `service/TenantIsolationTest` (cross-tenant lookup returns
empty; a plan change for another tenant is rejected).

## Stripe webhooks — signature verification (implemented)

`service/StripeWebhookService.handle` verifies the Stripe HMAC
signature with the endpoint secret **before** any payload is parsed
or stored. An unverified payload is rejected with 400 and nothing is
written. Order of operations is fixed and documented in the class:
verify → claim the event id → dispatch. Handlers are idempotent if
run twice anyway (they look up by Stripe id and update, never append
blindly).

- **Replay protection:** the Stripe event id is the primary key of
  `webhook_events`; a second delivery returns `DUPLICATE_SKIPPED`
  before any handler runs. The DB unique key is the guard; Redis is a
  fast-path cache only.
- **Out-of-order protection:** a subscription event is applied only
  if its Stripe `created` timestamp is newer than the last one
  applied; stale events are recorded and skipped.
- **Test mode only:** `config/StripeConfig` refuses any secret key
  that does not start with `sk_test_` at startup, so a misconfigured
  environment can never take real money. No live keys are accepted.

Tested: `service/StripeWebhookSignatureTest` (invalid signature,
tampered payload, wrong secret, valid signature, replayed event id —
all offline, HMAC computed as Stripe computes it) and
`service/WebhookIdempotencyTest` (duplicate claim, paid invoice not
applied twice).

## Input validation (implemented)

Bean Validation on every request DTO (`@NotBlank`, `@NotNull`,
`@DecimalMin`, …); invalid input is 400, never persisted. Money is
integer cents everywhere (`service/Money.java`) — no floating point.
Error responses are a fixed `{error, message}` envelope via
`web/GlobalExceptionHandler`; stack traces and internals are never
returned to clients.

## Parameterized queries — no string-concatenated SQL (implemented)

All queries are Spring Data derived queries or JPQL with bound
parameters. There is no string-concatenated SQL in the codebase, and
tenant ids are typed `UUID`s, so a tenant identifier can never be a
SQL fragment. Tested: `service/SqlInjectionParameterizationTest`
(classic `' OR '1'='1` payloads match nothing; a value full of SQL
metacharacters round-trips exactly; the table survives a `DROP TABLE`
payload).

## Idempotency-key abuse (implemented)

Beyond Stripe event ids, the Java API's `IdempotencyService` keys
replays on `(scope, key)` with a 24h Redis TTL backed by a Postgres
unique constraint, so a retried request returns the stored response
instead of re-executing. Keys are scoped per endpoint and tenant;
a key from one tenant cannot replay another tenant's operation.

## Rate limiting (auth endpoints only — honest gap)

Mutating `/auth/**` requests are rate-limited per IP to 30/min
(429 + `Retry-After`, `security/AuthRateLimitFilter.java`), on top
of the per-username lockout above. The **business APIs have no rate
limiting yet**: the API will accept unbounded requests from an
authenticated caller. In production this needs a per-tenant token
bucket (the pattern is demonstrated in the sibling project
meterflow, `ratelimit/RateLimitService.java`) in front of the ingest
and billing endpoints, plus the gateway rate limits the deployment
platform provides. This is a roadmap item, not a claim. There is no
CAPTCHA on login (a fake one would be theatre); a real CAPTCHA
belongs in front of login in production.

## Audit trail (implemented)

**Auth audit log:** `security/AuditLogService` — structured log lines
+ a bounded in-memory ring (500), readable at `GET /auth/admin/audit`
(Owner/Admin). Covers login success/failure, lockouts, MFA enrol/verify,
refresh, refresh-reuse (theft signal), logout/session revocation,
invitations, and permission-denied 403s. Secrets are never logged.

**Ledger audit trail:** The ledger is append-only and hash-chained
(`service/HashChainService`, `service/LedgerService`): every entry
links to the previous entry's hash, corrections are reversing entries
(never edits), and `GET /api/v1/ledger/verify-chain` recomputes the
chain. Webhook deliveries are stored with status and error message,
so failed events are replayable from the DLQ runbook without
re-charging anyone. Raw usage records and webhook events are never
updated or deleted through the API.

## Secrets handling (implemented)

- No secrets in the repo, in code, in logs or in tests. Stripe keys,
  the webhook secret, database credentials, demo passwords and the
  JWKS URI come from environment variables; `.env.example` documents
  the variable names with placeholder values only (`.env` is
  git-ignored).
- `.gitignore` excludes `*.env`, `*.pem`, `*.key`, `*secret*`.
- The Stripe secret key in tests is the placeholder
  `sk_test_test_only`; the webhook secret in tests is a fake
  `whsec_test_…` value, not a credential.

## Dependency / vulnerability scanning (implemented in CI)

- **GitHub dependency review** on every pull request
  (`.github/workflows/ci.yml`) — blocks merges that introduce a known
  vulnerable dependency.
- **Dependabot** (`.github/dependabot.yml`) — weekly updates for Maven
  and pip.
- **pip-audit** on the invoice-parser (`ci.yml`, python job) — fails
  the build on a known vulnerability. Found and fixed in Dec 2026:
  `pytest 8.3.4` and `starlette 0.41.3` (via fastapi) had known
  vulnerabilities; bumped to `pytest 9.0.3` and `fastapi 0.166.0`
  (starlette 1.10.0), re-verified with `pip-audit` clean and the
  parser test suite passing.
- **OWASP Dependency-Check** is the recommended local scan for the
  Java side (`mvn org.owasp:dependency-check-maven:check`); it is not
  wired into CI because it needs an NVD API key to run reliably, and
  no key is committed or required for this portfolio.

## Security headers, CORS, cookies (implemented)

- CSP `default-src 'none'; frame-ancestors 'none'; base-uri 'none';
  form-action 'none'` (a separate, docs-scoped CSP for Swagger UI,
  which needs same-origin scripts/styles), `X-Frame-Options: DENY`,
  `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`,
  `Permissions-Policy: camera=(), microphone=(), geolocation=()`;
  HSTS only when `app.auth.hsts-enabled` (on behind TLS, off
  locally).
- CORS allow-listed to dashboard origins only
  (`http://localhost:3000/3001/3002`), `Allow-Credentials: false`.
- Tokens live in the dashboard's `sessionStorage` (tab-scoped);
  the XSS trade-off is documented in `frontend/lib/auth.ts`.
  Production shape is HttpOnly/Secure/SameSite=Strict cookies
  behind a same-origin BFF or a real IdP. The invoice parser
  (FastAPI, :8000) has no auth — it parses what it is sent and
  stores nothing; that is documented as-is, not claimed otherwise.

## Key rotation runbook

- **Demo RSA key:** ephemeral — restart the app; all tokens die.
  No action needed beyond the restart.
- **Production IdP keys:** rotate at the IdP; the resource server
  re-fetches the JWKS. Old access tokens expire within 15 minutes;
  refresh families can be revoked via logout-all per user.
- **Demo passwords:** change the `DEMO_PASSWORD_*` variables and
  restart (passwords are hashed in memory at startup).

## Incident response

- **Leaked access token:** revoke the session
  (`DELETE /auth/sessions/{familyId}` or logout-all for the user);
  the access token dies with the family within 15 minutes at most.
  Check `GET /auth/admin/audit` for refresh-reuse events.
- **Leaked refresh token:** it is single-use — any use after the
  legitimate rotation triggers reuse detection and revokes the
  whole family automatically. Logout-all for the user as well.
- **Compromised account:** logout-all, change the password (demo:
  rotate the env var and restart; production: IdP password reset),
  review the audit log for invitations created by that user.
- **Suspected cross-tenant access:** RLS + application scoping
  enforce the boundary at two layers; a 200 for another tenant's
  data would be a bug in both, and is a reportable finding, not a
  data problem. The audit log shows which user and tenant each
  auth decision involved.

## Honest gaps (what is still demo-only or missing)

- **Demo issuer only.** No production IdP is wired; the demo issuer
  is local-only and its key is ephemeral. Wire a real IdP via
  `app.auth.jwk-set-uri` before any shared deployment.
- **In-memory auth stores.** Refresh families, revocation denylist,
  invitations and the audit ring live in memory — a restart clears
  them. Production must persist them (Postgres, hashed).
- **MFA is opt-in, not enforced** for Owner/Admin.
- **No live breached-password check** (HIBP interface in place,
  no-op demo implementation).
- **No CAPTCHA** on login (a fake one would be theatre).
- **No rate limiting on the business APIs** (auth endpoints only).
- **No API keys** in centledger (JWT-only; scoped API keys are
  demonstrated in the sibling project meterflow).

## Security tests

- `web/SecurityFilterChainTest` (9) — unauthenticated 401, READ_ONLY
  write 403, BILLING_OPS + canonical OWNER write 201, list scoped to
  claim tenant, token-without-tenant-claim 403, expired/invalid 401,
  wrong-tenant subscription id 404.
- `security/AuthMatrixTest` (5) — drift + ledger postings + usage
  record across roles; unauthenticated 401, expired 401, READ_ONLY /
  MEMBER 403, BILLING_OPS / OWNER / TENANT_ADMIN / ADMIN 201/200,
  READ_ONLY ledger reads ok.
- `security/DemoTokenServiceTest` (9) — real RS256 issue/verify,
  expired/wrong-audience/wrong-issuer/tampered rejected, refresh
  rotation + replay revokes family, revoked access token rejected,
  MFA challenge token authorises nothing else.
- `security/RefreshTokenStoreTest` (4) — rotation, replay revokes
  family, expiry, logout-all, unknown token.
- `security/TotpServiceTest` (5) — RFC 6238 vectors, window
  acceptance, far step rejected.
- `security/LoginAttemptServiceTest` (8) — lockout after 5 failures,
  expiry, case-insensitivity, password policy, bcrypt hashing,
  unknown roles dropped, duplicate username rejected.
- `security/AuthControllerTest` (6) — login, identical 401 for
  wrong password/unknown user, 423 lockout, MFA challenge flow,
  refresh rotation + replay, logout denylist, invitation flow.

Java tests were implemented but **not executed** in this build VM
(no Java/Maven/Docker here); the counts above are from the test
code, not a run. Do not treat them as passing until run.

## Queued: ledger-agent

A fourth project, ledger-agent (an AI agent for billing
operations), is queued after these three repos are live. It is a
separate service and a *client* of these APIs: it will authenticate
with its own scoped credentials, use read-only tools by default,
and any acting tool will be approval-gated with the approval id
travelling with the call and enforced server-side. No agent code
lives in this repo; see ledgerflow's `docs/adr/0012-*` for the
boundary note.

## Responsible disclosure

This is a personal portfolio project, not a production service. If
you find a security issue in this code, please report it to the
repository owner (Mohammed Nawaz) rather than opening a public issue
with exploit details. No bug bounty is offered. The honest scope
above is the point: the gaps are labelled as gaps, and nothing here
claims a certification, an audit, or production readiness.
