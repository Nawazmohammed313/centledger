# Real-world model: what centledger takes from Adyen (and Stripe)

This project is **modelled on Adyen's published architecture and on
Stripe's published docs**. It is original code, written from scratch
for this project. It is **not a fork**, contains **no copied code** —
Adyen's implementation is closed-source and was never available to
copy — and claims **no affiliation** with Adyen, Stripe, or any other
company named here. The ideas below come from the companies' own
public engineering writing, listed with exact links so any claim can
be checked.

## The Adyen sources

| # | Post | URL | What was taken from it |
|---|---|---|---|
| 1 | "Design to Duty: How we make architecture decisions at Adyen", 2021-07-28 | https://www.adyen.com/knowledge-hub/design-to-duty-adyen-architecture | The three-layer split (edge: availability + low latency; accounting: accuracy + reliability; data processing: throughput); the stateless Payments Acceptance Layer (PAL); "externally exposed systems are prohibited from writing to central databases"; idempotency via a distributed store at the edge; "design for 20x". |
| 2 | "Design to Duty: The Accounting and Reporting Systems at Adyen", 2021-08-23 | https://www.adyen.com/knowledge-hub/design-to-duty-adyen-architecture-part2 | Double-entry **templates** as the only way to add accounting records, **mathematically verified** to net to 0 for every combination of inputs; the PAL **local PostgreSQL queue + separate forwarder process** (the transactional outbox); Kafka considered but not adopted for exactly-once reasons at the time; PostgreSQL at scale as the accounting store. |
| 3 | "Updating a 50 terabyte PostgreSQL database", 2018-03-14 | https://www.adyen.com/knowledge-hub/updating-a-50-terabyte-postgresql-database | PostgreSQL as the system of record at very large scale; the discipline of pausing and queueing traffic to a cluster. Read for context, not copied as a procedure. |
| 4 | "The Adyen way of engineering: we design for 20x" | https://www.adyen.com/knowledge-hub/the-adyen-way-of-engineering--we-design-for-20x | Async API shape: validate on the external system, add to a local queue, return 202, notify later. |

These posts were read and verified 2026-12-11; the full research
notes are in the project's research record (`real-company-payment-
billing-projects`, 2026-12-11). Only the posts above are cited as
Adyen evidence — no third-party reconstruction of Adyen's system is
used anywhere in this repo.

## The Stripe sources

| # | Doc / post | URL | What was taken from it |
|---|---|---|---|
| 1 | "Ledger: Stripe's system for tracking and validating money movement", Stripe (2024) | https://stripe.dev/blog/ledger-stripe-system-for-tracking-and-validating-money-movement | Append-only ledger, corrections as revert + reprocess, clearing accounts must zero out, data quality as a scored property. The hash-chained ledger here is our own implementation of the same *idea*. |
| 2 | "How we built it: Usage-based billing", 2025-01-28 | https://stripe.com/blog/how-we-built-it-usage-based-billing | Async edge (stateless auth/validation, then an event bus); fast path / slow path split; never let a balance go negative unnoticed. |
| 3 | "Stripe's payments APIs: The first 10 years" | https://stripe.dev/blog/payment-api-design | Payments as a server-side state machine; fulfilment driven by webhooks off the critical path. |
| 4 | Idempotent requests (docs) | https://docs.stripe.com/api/idempotent_requests | Save the first response; retries return the saved response. Implemented for our webhook receiver in ADR-0013. |
| 5 | Receive Stripe events in your webhook endpoint (docs) | https://docs.stripe.com/webhooks | Verify `Stripe-Signature` on the raw body; return 2xx before complex logic; at-least-once, no ordering guarantee, dedupe on event id. |

## What centledger takes from Adyen, pattern by pattern

| Adyen pattern (published) | centledger's version (original code) | Where |
|---|---|---|
| Accounting records only via templates, mathematically verified sum-to-zero | `LedgerTemplate` + `LedgerTemplates`; symbolic coefficient check per amount name; verification in the constructor and at registry load | ADR-0011, `service/LedgerTemplate.java` |
| PAL: stateless edge, local Postgres queue, separate forwarder; edge never writes central DBs | `outbox_events` table in the same Postgres as the business rows + `OutboxRelay`; ledger postings stage their event in the same transaction | ADR-0012, `service/OutboxService.java`, `service/OutboxRelay.java` |
| Availability at the edge, strong consistency in accounting | Postings are synchronous in one transaction; Kafka fan-out is async and may lag without blocking writes | ADR-0012, `docs/architecture.md` |
| Java monorepo, PostgreSQL as the store | Java 21 / Spring Boot, PostgreSQL 16 as the only system of record | `docs/architecture.md` |
| Build core flows in-house, don't buy them | Ledger, idempotency, outbox, proration and dunning are hand-written here; Stripe is used only as the payment processor (test mode) | whole repo |

## What was deliberately NOT taken from Adyen

- **Scale numbers and sharding.** Adyen writes ~50 rows per payment
  lifetime, runs thousands of inserts/sec, and shards accounting
  across several PostgreSQL clusters with inter-cluster transfers.
  centledger is one database, one cluster, local-only. No Adyen
  scale figure is quoted as this project's result, and no sharding
  is implemented or claimed.
- **CockroachDB at the edge.** Adyen keeps idempotency state in
  CockroachDB next to its PALs. centledger keeps idempotency in the
  same PostgreSQL as everything else (ADR-0013) — one fewer system,
  and the unique constraint is the guarantee.
- **Kafka exactly-once.** Adyen explicitly did *not* adopt Kafka for
  its accounting stream because exactly-once was not supported at
  the time. centledger makes the same honest choice in the other
  direction: it uses Kafka for fan-out with at-least-once delivery
  and idempotent consumers, and never claims exactly-once.
- **202-on-queueing for writes.** Adyen's PAL returns 202 after
  queueing. centledger's ledger posting is synchronous (the caller
  gets the posting id in the same request); only the fan-out is
  async.
- **"Design for 20x" as a sizing claim.** The discipline (async
  boundaries, queue-and-forward) is adopted; no 20x capacity figure
  is claimed, because none has been measured.

## What was taken from Stripe, and what was not

- Taken: the ledger as an append-only, double-entry system of
  record; webhooks as at-least-once, unordered, untrusted until
  verified; idempotency as a saved response, not a retry hack.
- Not taken: Stripe's scale (300m transactions over Black
  Friday–Cyber Monday, 5 billion events/day), its Flink active-active
  pipeline, or its multi-region setup. None of those figures appear
  as this project's results anywhere in the repo.

## Attribution and scope

- Original project, built December 2026, inspired by Gopal
  Sabhadiya's publicly described FinTech ledger / Stripe SaaS
  billing work (see README). The Adyen and Stripe patterns above are
  a second, architectural influence, credited here.
- No affiliation with Adyen, Stripe, or Gopal Sabhadiya. No code
  copied from any of them. All tenants, customers, amounts and
  invoices are synthetic.
- Every number in this repo is either a measured local result
  (labelled with method and date) or a design target (labelled
  "target"). No figure from Adyen's or Stripe's posts is presented
  as this project's result.
