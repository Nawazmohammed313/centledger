# ADR-0001: Multi-tenancy via shared schema + Postgres RLS

Date: December 2026. Status: Accepted.

## Context

centledger serves many SaaS tenants from one deployment. A cross-tenant
read is the worst failure mode in this system — worse than downtime —
so isolation must not depend on every developer remembering a filter.

## Decision

- One shared schema; every tenant-scoped table carries `tenant_id`.
- **Two layers:** (1) application queries always scope by `tenant_id`
  (repositories take it explicitly; `TenantContext` comes from the JWT
  `tenant_id` claim); (2) Postgres row-level security policies in
  `V1__init.sql` require `app.current_tenant` to match the row.
- The app database role cannot bypass RLS.

## Alternatives considered

- **Database per tenant (rejected):** strongest isolation, but
  migrations, connection pooling and onboarding cost scale with tenant
  count, and cross-tenant reporting becomes a federation problem.
  Revisit if a tenant requires physical isolation for compliance.
- **Schema per tenant (rejected):** same operational cost as above at
  smaller scale; Flyway must run per schema.
- **Application-only filtering (rejected as the sole layer):** one
  missed `WHERE tenant_id = …` is a data breach. RLS exists precisely
  so a forgotten filter fails closed instead of leaking.
- **Discriminator column without RLS (rejected):** see above.

## Consequences

- Every query pays a small RLS check; acceptable for a billing system
  where correctness beats raw throughput.
- Tests must set the tenant explicitly (`TenantIsolationTest`); a test
  that "works" without a tenant is a smell.
- The `app.current_tenant` session variable must be set per
  transaction — a connection-pool leak of that variable would be a
  bug; the filter sets it from the JWT on each request.
