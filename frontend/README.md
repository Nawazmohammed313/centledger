# CentLedger Dashboard

Next.js 14 / TypeScript dashboard for the CentLedger multi-tenant
SaaS billing ledger. All data comes from the Java API
(`http://localhost:8080` by default) and the FastAPI invoice parser
(`http://localhost:8000`); every page shows loading, error, and empty
states. All data shown is synthetic demo data — Stripe test mode only,
no real customers.

## Run

```bash
npm install
npm run dev   # http://localhost:3000
```

Or with Docker Compose (profile `ui`, from the repo root):

```bash
docker compose --profile ui up -d dashboard   # http://localhost:3001
```

Start the backend first with `docker compose up -d` from the repo
root, and seed demo tenants with `scripts/seed.sql`.

Configuration: copy `.env.local.example` to `.env.local` to point the
dashboard at different API / invoice-parser URLs
(`NEXT_PUBLIC_API_BASE_URL`, `NEXT_PUBLIC_PARSER_BASE_URL`). `.env.local`
is git-ignored.

## Pages

- `/` — Tenant overview: subscriptions, open invoice balance,
  dunning / past-due count, ledger hash-chain validity, status charts.
- `/login` — Sign in with a JWT (see Auth below).
- `/subscriptions` — Subscriptions with trial / dunning history,
  create (seeded plan codes) and cancel-at-period-end. Write buttons
  are hidden without the TENANT_ADMIN / BILLING_OPS role.
- `/invoices` — Invoices with status filter, open balance, and chart.
- `/ledger` — Append-only ledger entries and hash-chain verification.
- `/parser` — Invoice-parser review queue: parse text or CSV, match
  pending invoices against ledger entries, accept / reject.
- `/webhooks` — Stripe webhook contract and stored-event shape.

## Auth — OAuth2/JWT + RBAC, matching the API

The Java API is an OAuth2 JWT resource server: every `/api/v1/**`
call needs a Bearer token, the tenant comes from the JWT's
`tenant_id` claim, and writes need Owner/Admin (TENANT_ADMIN or
BILLING_OPS). Sign in on `/login` with the demo issuer (demo-owner /
demo-admin / demo-member / demo-reader — see the repo `SECURITY.md`)
or paste a JWT from your IdP (`APP_AUTH_JWK_SET_URI`); the token
refreshes automatically on 401 (demo login only — a pasted token has
no refresh token). `lib/auth.ts` holds the token handling: sign-in,
TOTP second step, refresh-token rotation, logout, role helpers.
Tokens live in `sessionStorage` (this tab only); the trade-off is
documented at the top of `lib/auth.ts`. The demo issuer is local
only — see `SECURITY.md` and ADR-0010; a real IdP replaces it by
configuration.

The tenant switcher in the top bar shows the tenant and roles decoded
from the current token. Switching tenant means signing in with a
token for another tenant — there is no tenants list endpoint, and the
UI does not pretend otherwise. A 401 shows a sign-in prompt; a 403
explains the missing role. The invoice parser (`:8000`) has no auth —
it parses what it is sent and stores nothing.

## Components

- `components/DataTable.tsx` — generic typed table with an empty state.
- `components/BarChart.tsx` — dependency-free SVG bar chart.
- `components/StatCard.tsx`, `components/StatusBadge.tsx`.
- `components/State.tsx` — shared loading / error / empty states.
- `components/TenantSwitcher.tsx` — tenant + roles from JWT claims.
- `components/Nav.tsx` — primary navigation with a hamburger menu on phones.
- `lib/auth.ts` — JWT decode, roles, expiry, sign-in, token refresh, TOTP (sessionStorage only).
- `lib/api.ts` — typed fetch client (Bearer token + refresh-on-401, parser client).
- `lib/useApi.ts` — loading / error / refresh (+ polling) hook.

## Responsive design

Mobile-first; the dashboard is usable at 320px, 768px, 1024px, and
1440px+ with no page-level horizontal scroll, no clipped text, and no
overlapping elements.

- Navigation (`components/Nav.tsx`): desktop links in the header bar;
  below 768px they collapse behind a hamburger button that opens a
  stacked menu.
- Grids stack: stat cards are 1 column on phones, 2 from `sm`, 4 on
  `lg`; the two chart cards stack below `lg`; the parser's two panels
  and the webhooks cards stack below `lg`.
- Tables (`components/DataTable.tsx`): scroll horizontally inside
  their card on narrow screens; cells stay on one line by default and
  long sentence-like columns wrap (`wrap`, e.g. ledger memos, dunning
  failure reasons, parser exceptions and match reasons). The webhooks
  reference table also scrolls inside its card.
- Charts (`components/BarChart.tsx`): the SVG measures its container
  (ResizeObserver) and redraws in real pixels, so text stays readable
  at any width; on narrow screens value labels are dropped and every
  nth x-axis label is shown so labels never overlap.
- Touch targets: buttons, inputs, selects, and textareas are at least
  44px tall on phones (see `app/globals.css`), mobile-menu links are
  44px, and form text is 16px on phones so iOS Safari does not
  auto-zoom on focus. No text smaller than 12px anywhere.
- `app/globals.css` also guards against page-level horizontal scroll
  (`overflow-x: clip`); long ids and URLs break inside their
  containers (`break-all` / `break-words`).

Verification (Dec 2026): widths 320 / 768 / 1024 / 1440 checked by
code inspection (Tailwind classes, overflow utilities, viewport meta,
container widths) plus `npm run typecheck`, `npm test`, and
`npm run build` — all passing. No live browser render was run in the
build VM (no browser binary available; the Playwright Chromium
download failed), so this is inspection + build verification, not a
visual check — re-check visually in a real browser at 320px before
relying on it.

Queued ledger-agent: when its frontend is built, it must meet this
same responsive baseline (320/768/1024/1440, hamburger nav,
scrollable tables, fluid charts, 44px touch targets). Ledger-agent
itself is not built here; this is only the recorded requirement.

## Honest gaps

- **No plans list.** There is no GET plans endpoint in v0.1; the
  create-subscription form lists the plan codes seeded by
  `V1__init.sql` (starter / growth / scale) and says so.
- **No webhook-events list.** There is no GET webhook-events
  endpoint in v0.1; `/webhooks` documents the contract and the
  stored-event shape instead of faking a delivery table.
- **Parser review decisions are local.** Accept / Reject in the
  review queue is kept in the tab — there is no review endpoint in
  v0.1, so a decision here posts nothing to the ledger.
- **No live WebSocket feed.** Charts are client-side SVG from API
  aggregates; pages poll (60 s on the overview) or refresh on demand.
