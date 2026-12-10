# ADR-0010: Demo issuer + refresh rotation, canonical roles, drift guard

Date: December 2026. Status: Accepted.

## Context

centledger already had the strongest auth in the portfolio: an
OAuth2 JWT resource server, RBAC (TENANT_ADMIN / BILLING_OPS /
READ_ONLY), tenant isolation enforced twice (application scoping +
Postgres RLS), and Stripe webhook HMAC verification. What it did
not have:

- **No token issuance.** The resource server accepted tokens but
  issued none — local development needed an external IdP or the
  test profile, and there was no refresh, logout or session story.
  The old docs said "token lifetime and refresh rotation are the
  identity provider's policy", which was honest but meant the demo
  could not be run end-to-end without one.
- **One unguarded write.** `POST /api/v1/billing/drift` had no
  `@PreAuthorize` — any authenticated caller could run drift
  detection (read-shaped, but a write endpoint by method).
- **A 409 where a 403 belonged.** A token without a `tenant_id`
  claim reached the service layer and failed loudly via
  `TenantContext.require()` (409). Authenticated-but-authorised-
  for-nothing is a 403, and the cross-tenant contract should be
  uniform.
- **Role names diverged from the portfolio.** The sibling projects
  use canonical OWNER / ADMIN / MEMBER / READ_ONLY; centledger used
  TENANT_ADMIN / BILLING_OPS / READ_ONLY, and had no MEMBER role.

## Decision

### Demo issuer (local only) + refresh rotation

- The shared demo-issuer module from ledgerflow/meterflow, adapted
  (`security/` package): ephemeral RSA-2048 keypair per process
  start, public key at `/.well-known/jwks.json`; access tokens 15
  min (RS256); refresh tokens opaque, SHA-256-hashed, 7-day TTL,
  single-use rotation, replay = whole family revoked (theft signal).
  Logout denylists the access `jti`; sessions listable/revocable.
- Demo passwords from env vars, policy-checked, bcrypt-hashed in
  memory; 5-failure / 15-minute lockout (423) + 30/min per-IP auth
  rate limit (429). TOTP (RFC 6238) enrol/verify/challenge, opt-in.
  OIDC config endpoint is interface-only.
- Demo users are seeded on the seeded tenants from `scripts/seed.sql`:
  demo-owner + demo-admin on acme-demo
  (`11111111-1111-1111-1111-111111111111`), demo-member on
  globex-demo (`22222222-2222-2222-2222-222222222222`) so
  cross-tenant behaviour is visible, demo-reader on acme-demo.
- A real IdP replaces the demo issuer by configuration only
  (`app.auth.jwk-set-uri`, `app.auth.demo-enabled=false`). The
  `JwtDecoder` bean validates signature via JWKS, issuer, audience,
  expiry (60 s clock skew), then the logout denylist — one generic
  401, never revealing which check failed.

### Canonical roles + legacy aliases

- Canonical names are OWNER / ADMIN / MEMBER / READ_ONLY.
  `security/Roles.java` maps the legacy names both ways:
  `TENANT_ADMIN` grants `ROLE_OWNER` + `ROLE_TENANT_ADMIN`,
  `BILLING_OPS` grants `ROLE_ADMIN` + `ROLE_BILLING_OPS`, so
  existing tokens and tests keep working. Demo-user and invitation
  roles are canonicalised at the door (`Roles.canonical`), so new
  tokens always carry canonical names.
- Every write `@PreAuthorize` now lists
  `OWNER, ADMIN, TENANT_ADMIN, BILLING_OPS`. MEMBER has no writes
  in centledger (writes are Owner/Admin only) — unlike the siblings,
  where MEMBER has operational writes; that is a deliberate
  difference (billing writes are Owner/Admin-only here) and is
  stated in `SECURITY.md`.

### Drift guard + 403 for tenantless tokens

- `POST /api/v1/billing/drift` gets
  `@PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")`.
- `TenantFilter` rejects an authenticated JWT without a
  `tenant_id` claim on `/api/v1/**` with 403 (the Stripe webhook
  is unaffected — it carries no JWT). `SecurityFilterChainTest`
  updated from 409 to 403.

### Headers, CORS, JSON errors

- `SecurityConfig` now sets the shared header set (CSP incl. a
  docs-scoped policy for Swagger UI, frame denial, nosniff,
  no-referrer, Permissions-Policy, HSTS only behind TLS), CORS
  allow-listed to dashboard origins with credentials off, and JSON
  401/403 handlers that audit (login failures, permission denials).
  The Stripe webhook stays permitAll (HMAC is its auth).

## Alternatives considered

- **Keep "IdP only" and document the demo gap:** rejected — the
  demo could not be run end-to-end, and the dashboard's /login page
  was paste-a-JWT only. The demo issuer is the same module as the
  siblings, clearly labelled local-only.
- **Rename the legacy roles outright:** rejected — it would break
  existing tokens and the tests that prove the mapping. Dual
  mapping + canonicalisation at the door gets the new names without
  breaking the old ones.
- **Persist the auth stores now (Postgres):** deferred — the stores
  (refresh families, denylist, invitations, audit ring) are
  in-memory, labelled as such in `SECURITY.md`. Persisting them is
  the production follow-up.

## Consequences

- The dashboard /login gains demo login + MFA step (paste-a-JWT
  kept as a fallback), token refresh on 401, and the demo script
  mints its token via login.
- `scripts/demo-curls.sh` and the README walkthrough sign in first;
  `docs/security.md` is now an identical copy of `SECURITY.md`.
- Tests: 37 new security tests (`security/` package: token service,
  refresh store, TOTP, lockout/user store, auth controller, endpoint
  matrix) + 3 new/changed in `SecurityFilterChainTest`. Counts are
  from the test sources, not a run (no JVM in the build VM).
- MFA is opt-in, not enforced for Owner/Admin; no live
  breached-password check; no CAPTCHA; no rate limiting on the
  business APIs. All labelled in `SECURITY.md`.
