# ADR-0002: Double-entry ledger with a hash-chained audit trail

Date: December 2026. Status: Accepted.

## Context

The ledger is the system of record. Auditors and customers need to
trust that a posted entry was never edited, and that every posting
balances to the cent.

## Decision

- Money is integer cents (`Money`, `long`); no floating point.
- Every posting has ≥2 legs sharing a `posting_id`; debits equal
  credits or the transaction is rejected before anything is written
  (`LedgerService.post`).
- Entries are append-only: no update/delete path exists in the code.
  Corrections are reversing entries.
- Each entry stores `previous_hash` and `entry_hash =
  SHA-256(previous_hash || canonical entry bytes)`; `verifyChain()`
  recomputes the chain and fails on any edit, insertion or deletion.

## Alternatives considered

- **Single-entry bookkeeping (rejected):** simpler, but a single-entry
  system cannot prove it balances, and reconciliation becomes
  guesswork. Double-entry is the standard for a reason.
- **Decimal money (rejected):** `BigDecimal` is workable, but integer
  cents make rounding explicit (proration rounds once, half-up, per
  leg) and make "reconciles to the cent" a property of the types.
- **External audit log / blockchain (rejected):** an external log adds
  a dependency and a consistency problem of its own; a hash chain
  inside Postgres gives tamper-evidence with no new infrastructure.
  It detects tampering; it does not replace backups or access control.
- **Mutable entries with an audit table (rejected):** two sources of
  truth that can disagree. Append-only means the ledger *is* the audit
  trail.

## Consequences

- Reads that need a balance sum legs (`balanceCents`); for high
  volume this wants a materialised balance — a documented follow-up,
  not a present optimisation.
- Hash verification is O(n) per tenant; run it as a scheduled job,
  not on every request.
