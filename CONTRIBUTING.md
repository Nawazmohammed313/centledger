# Contributing to centledger

Original code only. This repo is the author's own work: no forks, no
copied code. Licence is proprietary — Copyright (c) 2026 Mohammed
Nawaz, All Rights Reserved. Never add an Apache/MIT licence, and never
backdate a commit, PR, or merge — everything carries its real
December 2026 date.

Stripe is test mode only. No live keys are accepted by configuration
validation.

## Branching strategy (the rule, not a suggestion)

Feature branches only. **No direct commits to `main`, ever.**

- `main` is always green and deployable. Every change lands on a
  feature branch, goes through a real pull request, passes CI, is
  reviewed (the diff is actually read), merges, and then the branch is
  deleted.
- Branch names follow the plan in [`docs/branching.md`](docs/branching.md):
  `pr/01-core-domain`, `pr/02-kafka-idempotency`, … — one branch per
  PR, short-lived, no long-lived `dev`/`develop` branches.
- Each PR is one feature, self-contained, compiling, and tested. The
  six merge commits per repo **are** the history: do not squash them
  into one commit, do not rewrite history, do not backdate.
- After the six planned PRs, new work uses `feat/<area>-<short-name>`
  (e.g. `feat/stripe-tax`, `feat/parser-ocr`) and follows
  the same branch → PR → review → merge → delete sequence.
- Merge criteria: CI green (see below), the diff reviewed, no
  unresolved review comments, branch deleted after merge.

## Commit convention

Semantic, atomic, honest:

- One logical change per commit. A commit that mixes an unrelated
  refactor with a feature is two commits.
- Message format: `type(scope): what changed and why` — e.g.
  `feat(webhooks): claim the Stripe event id before dispatch`,
  `fix(ledger): reject unbalanced postings before writing legs`,
  `test(webhooks): duplicateWebhookIsNotReprocessed`,
  `refactor(ledger): extract posting validation from post()`,
  `docs(branching): record the branch to PR to merge sequence`,
  `chore(ci): add Ruff to the invoice-parser job`.
  Types: `feat`, `fix`, `test`, `docs`, `refactor`, `chore`.
- No `wip`, `asdf`, or empty commits in the final history. If a commit
  message cannot say what changed and why, the change is not ready.

## Code standards

- **SOLID / Clean Code:** one responsibility per class; small focused
  methods (aim for under 30 lines — a longer method must be one
  coherent flow with guard clauses, not several jobs glued together);
  no god classes; no duplication — shared logic (money, idempotency,
  tenant scoping, dunning schedule) is extracted once and named for
  what it does; names reveal intent (`LedgerService.postBalancedEntry`,
  not `Manager2.doStuff`); no abbreviations that obscure meaning.
- **No magic numbers:** every literal that means something is a named
  constant (`STALE_EVENT_TOLERANCE_SECONDS`, `RETRY_SCHEDULE`), with a
  comment saying why that value.
- **No dead weight:** no commented-out code, no dead code, no unused
  imports or variables, no `TODO` / `FIXME` / `lorem` in main paths.
- **Tests describe behaviour:** `shouldRejectUnbalancedPosting`,
  `duplicateWebhookIsNotReprocessed` — a test name is a sentence
  about what the code must do.
- **Formatting is enforced, not debated:** Java is
  google-java-format via Spotless (`./mvnw spotless:apply` before
  pushing; `./mvnw spotless:check` runs on every build). TypeScript is
  Prettier (`npm run format` in `frontend/`). Python is Ruff
  (`ruff check` / `ruff format` in `invoice-parser/`).
  An unformatted PR cannot merge.

## Quality gates (all must pass for a PR to merge)

| Gate | Command / job |
| --- | --- |
| Java build + tests | `./mvnw -B verify` (Postgres + Redis services in CI) |
| Format check (Java) | `./mvnw spotless:check` (bound to `verify`) |
| Invoice-parser tests | `python -m pytest -q` in `invoice-parser/` |
| Python lint + format | `ruff check .` and `ruff format --check .` in `invoice-parser/` |
| Python dependency scan | `pip-audit -r requirements.txt` |
| Frontend lint / typecheck / test / build | `npm run lint`, `npm run typecheck`, `npm test`, `npm run build` in `frontend/` |
| Frontend format | `npm run format:check` in `frontend/` |
| Dependency vulnerability review | `dependency-review-action` on PRs |
| SonarCloud quality gate (new code: no new bugs/vulnerabilities, no new code smells above the default threshold, coverage on new code) | `sonar` CI job — see `docs/SONAR.md`; locally `scripts/sonar-local.sh` |

## What is queued, not built here

`ledger-agent` — an AI agent for billing operations (natural-language
ledger queries, anomaly detection, reconciliation assistant with human
review, RAG, tool-calling, audit trail) — is the queued fourth
project. It is **not** built in this repo. When it is built, it
follows this same branching strategy, commit convention, code
standards, and quality gates, plus the standards confirmed for it:
clean code, feature-branch → PR → main, no hiring-manager framing in
docs, `.env` / Maven configuration, Swagger/OpenAPI, responsive UI,
Figma designs, real-world authn/authz, security, edge cases, and
scalable / reliable / observable / event-driven design — no
backdating, All Rights Reserved. Deployment is local-only for now
(docker-compose + Kubernetes manifests, no live cloud deployment,
no demo URL).
