# invoice-parser

Python / FastAPI service that parses synthetic invoices and matches
them to ledger entries. Original code; synthetic data only.

## Run

```bash
pip install -r requirements.txt
uvicorn app.main:app --port 8000
# docs: http://localhost:8000/docs
```

Or with Docker Compose from the repo root (service `invoice-parser`).

## Configuration (`.env`)

The parser is stateless and takes **no secrets**: it parses what it
is sent and returns the result, storing nothing, and it never calls
the Java API (the API calls it). The only setting is the port —
`PORT` (default `8000`; copy `.env.example` to `.env` to set it
locally, or set `PARSER_PORT` in the repo-root `.env` for Compose).
Python dependencies are pinned in `requirements.txt`; dev tools
(pytest, ruff) in `requirements-dev.txt`.

## API docs (OpenAPI / Swagger UI)

FastAPI generates the docs from the code — no hand-maintained spec
to drift:

- Swagger UI: <http://localhost:8000/docs>
- Machine-readable spec: <http://localhost:8000/openapi.json>
- Committed copy: [`openapi.json`](openapi.json) — regenerate with
  `scripts/generate-parser-openapi.py` after changing an endpoint;
  CI regenerates and fails if the committed copy is stale.

No auth: the service holds no customer data and stores nothing.

## Test

```bash
python -m pytest -q
```

## Endpoints

- `GET /health` — liveness (process is up)
- `GET /health/ready` — readiness (serving traffic)
- `GET /metrics` — Prometheus text exposition
  (`centledger_parser_requests_total{endpoint,outcome}`)
- `POST /parse/text` — `{"text": "..."}` → fields + `exceptions`
- `POST /parse/csv` — `{"csv": "..."}` → one result per row
- `POST /match` — `{"invoices": [...], "ledger_entries": [...]}` → matched / exceptions

Inputs over 1,000,000 characters are rejected with 413 (the Java
client enforces the same limit before sending — ADR-0008).

## Matching rule

Exact match only: invoice number + amount in cents + currency must
all agree. Anything else is returned as an exception for human
review — a near-match is never auto-posted. See `app/matcher.py`.
