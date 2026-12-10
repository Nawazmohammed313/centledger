"""centledger invoice-parser service (FastAPI).

POST /parse/text  — parse invoice plain text, return fields + exceptions
POST /parse/csv   — parse invoice CSV, return one result per row
POST /match       — match parsed invoices against supplied ledger refs
GET  /health      — liveness (process is up)
GET  /health/ready — readiness (serving traffic)
GET  /metrics     — Prometheus text exposition (no extra dependency)

The service holds no customer data and stores nothing: it parses what
it is sent and returns the result. Matching against the real ledger
is done by the Java API, which calls /match with ledger refs.

Resilience (ADR-0008): inputs over MAX_INPUT_CHARS are rejected with
413 at this service as well as in the Java client, so a giant body
cannot DoS the parser; /metrics exposes per-endpoint outcomes so a
parser outage is visible as a parser outage, not as noise on the
API dashboard.
"""

from __future__ import annotations

from collections import Counter

from fastapi import FastAPI, HTTPException, Response
from pydantic import BaseModel, Field

from .matcher import LedgerEntryRef, MatchResult, match_all
from .parser import ParsedInvoice, parse_csv, parse_text

app = FastAPI(
    title="centledger invoice-parser",
    version="0.1.0",
    description=(
        "Parse synthetic invoices and match them against ledger entries. "
        "The service holds no customer data and stores nothing: it parses "
        "what it is sent and returns the result. Matching is exact only — "
        "invoice number + amount in cents + currency must all agree; "
        "anything else is an exception for human review, never an "
        "auto-posted match. Interactive docs: /docs (Swagger UI); "
        "machine-readable spec: /openapi.json (a committed copy lives in "
        "openapi.json next to this service's README)."
    ),
    license_info={"name": "Proprietary — Copyright (c) 2026 Mohammed Nawaz. All Rights Reserved."},
    openapi_tags=[
        {"name": "Parsing", "description": "Parse invoice text / CSV into structured fields."},
        {"name": "Matching", "description": "Match parsed invoices against ledger refs."},
        {"name": "Operations", "description": "Health, readiness and Prometheus metrics."},
    ],
)

# Maximum request input, in characters. Enforced here (413) and in the
# Java client (rejected before sending). 1M chars is far above any
# real invoice batch; the limit exists so a pathological body cannot
# exhaust parser memory or CPU.
MAX_INPUT_CHARS = 1_000_000

# Hand-rolled Prometheus counters (no prometheus_client dependency:
# the parser's dependency list stays minimal and audited). Keys are
# (endpoint, outcome); outcomes are "ok" and "error" (validation /
# oversize / unexpected). Counters only — no per-invoice labels, so
# cardinality cannot grow with traffic.
_REQUESTS = Counter()


def _count(endpoint: str, outcome: str) -> None:
    _REQUESTS[(endpoint, outcome)] += 1


def _counted(endpoint: str, func):
    """Run ``func`` once, counting ok/error for /metrics.

    The three parse/match endpoints used to duplicate the same
    try/except-count block (Sonar duplication). The broad ``except
    Exception`` lives in exactly this one place on purpose: it only
    counts the failure and re-raises, so FastAPI still converts it to
    a 500 and logs it — the handler never swallows an error or turns
    it into a wrong success.
    """
    try:
        result = func()
    except Exception:
        _count(endpoint, "error")
        raise
    _count(endpoint, "ok")
    return result


class TextRequest(BaseModel):
    text: str = Field(
        description="Raw invoice plain text to parse.",
        examples=[
            "Invoice # INV-2026-0042\nFrom: Acme Supplies Ltd\nDate: 2026-01-15\nTotal: $99.00\n"
        ],
    )


class CsvRequest(BaseModel):
    csv_text: str = Field(
        alias="csv",
        description="Raw invoice CSV text; one invoice per row.",
        examples=[
            "invoice_number,vendor,amount,date\nINV-2026-0042,Acme Supplies Ltd,99.00,2026-01-15\n"
        ],
    )


class MatchRequest(BaseModel):
    invoices: list[ParsedInvoice] = Field(description="Parsed invoices to match.")
    ledger_entries: list[LedgerEntryRef] = Field(
        default_factory=list,
        description="Ledger refs to match against (invoice number + amount + currency).",
    )


class MatchResponse(BaseModel):
    results: list[MatchResult]
    matched: int = Field(description="Number of invoices exactly matched.")
    exceptions: int = Field(description="Number of invoices left for human review.")


@app.get(
    "/health",
    tags=["Operations"],
    summary="Liveness — process is up",
    response_description="Always 200 while the process answers.",
)
def health() -> dict:
    return {"status": "ok", "service": "centledger-invoice-parser"}


@app.get(
    "/health/ready",
    tags=["Operations"],
    summary="Readiness — serving traffic",
    response_description="200 with ready=true; the parser has no dependencies to check.",
)
def ready() -> dict:
    # Readiness is distinct from liveness so Compose/Kubernetes can
    # tell "process up" from "serving". The parser has no dependencies
    # (no database, no downstream), so readiness is the process being
    # up and able to serve — which is exactly what this endpoint proves
    # by answering. If the parser ever gains a dependency, this is
    # where its check belongs.
    return {"status": "ok", "service": "centledger-invoice-parser", "ready": True}


@app.get(
    "/metrics",
    tags=["Operations"],
    summary="Prometheus text exposition",
    response_description="text/plain metrics: centledger_parser_requests_total by endpoint and outcome.",
)
def metrics() -> Response:
    """Prometheus text exposition for the request counters."""
    lines = [
        "# HELP centledger_parser_requests_total Total parser requests by endpoint and outcome",
        "# TYPE centledger_parser_requests_total counter",
    ]
    for (endpoint, outcome), count in sorted(_REQUESTS.items()):
        lines.append(
            f'centledger_parser_requests_total{{endpoint="{endpoint}",outcome="{outcome}"}} {count}'
        )
    return Response(content="\n".join(lines) + "\n", media_type="text/plain; version=0.0.4")


@app.post(
    "/parse/text",
    response_model=ParsedInvoice,
    tags=["Parsing"],
    summary="Parse invoice plain text",
    description="Extract invoice number, vendor, amount (cents), currency, date and "
    "subscription id from free text. Anything the parser cannot determine with "
    "confidence is returned in `exceptions` for human review — never a guessed value.",
    responses={
        413: {"description": "Input exceeds the 1,000,000-character parser limit."},
        422: {"description": "Validation failed (e.g. missing text field)."},
    },
)
def parse_text_endpoint(req: TextRequest) -> ParsedInvoice:
    if len(req.text) > MAX_INPUT_CHARS:
        _count("/parse/text", "error")
        raise HTTPException(
            status_code=413,
            detail=f"text exceeds the {MAX_INPUT_CHARS}-character parser limit",
        )
    return _counted("/parse/text", lambda: parse_text(req.text))


@app.post(
    "/parse/csv",
    response_model=list[ParsedInvoice],
    tags=["Parsing"],
    summary="Parse invoice CSV (one result per row)",
    description="One ParsedInvoice per CSV row; a row that cannot be parsed with "
    "confidence comes back with its fields in `exceptions` instead of failing the batch.",
    responses={
        413: {"description": "Input exceeds the 1,000,000-character parser limit."},
        422: {"description": "Validation failed (e.g. missing csv field)."},
    },
)
def parse_csv_endpoint(req: CsvRequest) -> list[ParsedInvoice]:
    if len(req.csv_text) > MAX_INPUT_CHARS:
        _count("/parse/csv", "error")
        raise HTTPException(
            status_code=413,
            detail=f"csv exceeds the {MAX_INPUT_CHARS}-character parser limit",
        )
    return _counted("/parse/csv", lambda: parse_csv(req.csv_text))


@app.post(
    "/match",
    response_model=MatchResponse,
    tags=["Matching"],
    summary="Match parsed invoices against ledger refs",
    description="Exact match only: invoice number AND amount (cents) AND currency must "
    "all agree. A near-match is never auto-posted — it is returned as an exception "
    "with a reason (e.g. currency_mismatch) for human review.",
    responses={
        422: {"description": "Validation failed (e.g. missing invoices list)."},
    },
)
def match_endpoint(req: MatchRequest) -> MatchResponse:
    results = _counted("/match", lambda: match_all(req.invoices, req.ledger_entries))
    return MatchResponse(
        results=results,
        matched=sum(1 for r in results if r.matched),
        exceptions=sum(1 for r in results if not r.matched),
    )
