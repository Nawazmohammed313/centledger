# ADR-0008: Resilient client for the invoice-parser (timeouts, retries, breaker)

Date: December 2026. Status: Accepted.

## Context

The Java API calls the Python invoice-parser over HTTP
(`InvoiceParserClient`). Until now the only caller was the dashboard
(frontend → parser directly); the API had no parser client at all,
so server-side parse/match — matching against the real ledger refs,
which only the API can read — was impossible. A new client needs the
resilience the boundary deserves: the parser is CPU-bound, heuristic,
and separately deployed, so it will be slow or down at exactly the
moment someone is parsing invoices. Billing must never notice.

## Decision

- **New client: `InvoiceParserClient`** (`service/`, Spring
  `RestClient`, no new dependency). Endpoints: `POST /parse/text`,
  `POST /parse/csv`, `POST /match`. Base URL from
  `centledger.parser.base-url` (Compose: `http://invoice-parser:8000`).
- **Timeouts:** connect 1 s, read 5 s. Parsing is CPU-bound, so the
  read timeout is longer than ledgerflow's metering client (2 s) —
  the number is a property of the downstream, not a copy-paste.
- **Retries:** max 2, exponential backoff with jitter, on 5xx / I-O
  failures only. Never on 4xx (including the parser's 413 for
  oversize input — retrying the same oversize body cannot help).
  Parse requests are safe to retry: the parser is stateless and a
  retry has no effect beyond recomputation.
- **Circuit breaker:** 5 consecutive failures open the breaker for
  30 s, then a half-open probe. While open, calls fail fast with
  `ParserUnavailableException` (HTTP 503 from the controller). The
  breaker is dependency-free (same design as ledgerflow's
  `ServiceCircuitBreaker`, copied per-repo — each portfolio project
  is standalone and takes no cross-repo dependency).
- **Size guard, both sides:** the client rejects text/CSV over
  1,000,000 characters before sending; the parser rejects the same
  limit with 413. The limit is a property of the boundary, enforced
  at both ends so a caller cannot DoS the parser with a giant body
  and the parser cannot be blamed for a client that never checked.
- **Degradation contract:** the parser is never on a billing write
  path. `POST /api/v1/invoices/parser/parse/*` and `/match` are
  operator tools (RBAC: `TENANT_ADMIN` / `BILLING_OPS`). When the
  parser is down they return 503 with a structured error; no billing
  state changes, no invoice is auto-posted, and no match result is
  invented. `/match` returns matches and exceptions only — a
  near-match is never auto-posted (ADR-0004).
- **Tenant scoping:** the parser is tenant-agnostic and stores
  nothing, but the API only ever sends it the caller's own data:
  `/match` builds ledger refs from the JWT tenant's invoices
  (`TenantContext.require()`), and parse endpoints accept text the
  authenticated caller supplies for their own tenant. The parser
  cannot leak one tenant's data to another because it never holds
  any tenant's data.

## Alternatives considered

- **No server-side client; dashboard calls the parser only
  (rejected):** the dashboard cannot read ledger refs (it has no
  direct DB access), so server-side matching against the real ledger
  would stay impossible. The client is what makes `/match` real.
- **Resilience4j (rejected):** a framework for a three-method client
  is overkill; the hand-rolled breaker is ~100 lines, fully tested,
  and has no defaults nobody reads.
- **Synchronous parse on the invoice-ingest write path (rejected):**
  a slow parser would block billing writes. Parse is an operator
  action, decoupled from billing writes, by design.
- **Caching parse results (rejected for now):** parse is cheap and
  deterministic; a cache would add invalidation questions for no
  measured need.

## Consequences

- The API can now parse and match server-side, against the real
  ledger, with the failure mode (503, degrade) instead of a hang.
- The client is covered by unit tests (`InvoiceParserClientTest`
  against a real local HTTP server; `ServiceCircuitBreakerTest`;
  `InvoiceParserControllerTest` through MockMvc with the real
  security filter chain).
- The parser's own hardening (readiness endpoint, Prometheus
  metrics, 413 on oversize input) is the other half of this ADR;
  see `invoice-parser/README.md`.
