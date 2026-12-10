# ADR-0004: Invoice parsing is a separate Python/FastAPI service

Date: December 2026. Status: Accepted.

## Context

Parsing invoices (CSV / extracted PDF text) is heuristic work: field
extraction can fail, formats drift, and a parser bug should never
take down billing. It is also a natural Python job, while the ledger
is a natural Java job.

## Decision

- A separate `invoice-parser` service (Python 3.12, FastAPI, pure
  standard-library parsing in `app/parser.py`).
- It stores nothing and holds no customer data; it parses what it is
  sent and returns fields plus exceptions.
- Matching is exact-only (invoice number + amount in cents +
  currency); anything else is an exception for human review
  (`app/matcher.py`). A near-match is never auto-posted.
- The Java API calls it over HTTP; if the parser is down, invoice
  ingestion degrades — billing does not.

## Alternatives considered

- **Parsing inside the Java API (rejected):** couples a heuristic,
  frequently-changing parser to the money-critical service; a parser
  crash or bad deploy takes down billing.
- **An LLM / ML extraction service (rejected for this project):**
  non-deterministic output is a poor fit for a ledger, where every
  field needs an auditable reason. Deterministic regex + explicit
  exceptions are reviewable; an LLM's confidence is not. Revisit if
  invoice formats become genuinely unstructured.
- **Auto-posting near-matches with a tolerance (rejected):** a wrong
  match in a ledger is worse than a queue a human clears. Exact match
  or exception.

## Consequences

- Two services to run (Compose handles this), two test suites
  (JUnit + pytest).
- The parser's contract is its HTTP API + the matching rule; either
  side can change implementation without the other caring.
