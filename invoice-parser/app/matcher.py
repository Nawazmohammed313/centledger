"""Match parsed invoices to ledger entries.

Matching is exact and conservative: an invoice matches a ledger entry
only when invoice number AND amount (cents) AND currency all agree.
Anything else is an exception for human review — a near-match is never
auto-posted, because a wrong match in a ledger is worse than a queue
a human has to clear.
"""

from __future__ import annotations

from dataclasses import dataclass

from .parser import ParsedInvoice


@dataclass
class LedgerEntryRef:
    invoice_number: str
    amount_cents: int
    currency: str = "USD"
    posting_id: str | None = None


@dataclass
class MatchResult:
    invoice: ParsedInvoice
    matched: bool
    matched_posting_id: str | None = None
    reason: str = ""


def match_invoice(invoice: ParsedInvoice, entries: list[LedgerEntryRef]) -> MatchResult:
    if invoice.exceptions:
        return MatchResult(
            invoice, False, None, "parse_exceptions: " + ",".join(invoice.exceptions)
        )
    if invoice.invoice_number is None or invoice.amount_cents is None:
        return MatchResult(invoice, False, None, "incomplete_invoice")
    for entry in entries:
        if (
            entry.invoice_number == invoice.invoice_number
            and entry.amount_cents == invoice.amount_cents
            and entry.currency == invoice.currency
        ):
            return MatchResult(invoice, True, entry.posting_id, "exact_match")
    # Near-miss diagnostics: same number, wrong amount or wrong currency.
    for entry in entries:
        if entry.invoice_number == invoice.invoice_number:
            if entry.currency != invoice.currency:
                return MatchResult(
                    invoice,
                    False,
                    None,
                    f"currency_mismatch: invoice={invoice.currency} ledger={entry.currency}",
                )
            return MatchResult(
                invoice,
                False,
                None,
                f"amount_mismatch: invoice={invoice.amount_cents} ledger={entry.amount_cents}",
            )
    return MatchResult(invoice, False, None, "no_ledger_entry_for_invoice_number")


def match_all(invoices: list[ParsedInvoice], entries: list[LedgerEntryRef]) -> list[MatchResult]:
    """Match a batch, consuming each ledger entry at most once: a
    duplicate invoice number in the file (the same invoice delivered
    twice) matches the first time and is an exception the second time,
    instead of settling one ledger entry twice. Entries with no
    posting_id cannot be tracked this way and may match more than once;
    the caller should always supply posting ids for batch matching."""
    consumed_posting_ids: set[str] = set()
    results: list[MatchResult] = []
    for invoice in invoices:
        result = match_invoice(invoice, entries)
        if result.matched and result.matched_posting_id is not None:
            if result.matched_posting_id in consumed_posting_ids:
                results.append(
                    MatchResult(
                        invoice,
                        False,
                        None,
                        "duplicate_invoice_number: ledger entry already matched",
                    )
                )
                continue
            consumed_posting_ids.add(result.matched_posting_id)
        results.append(result)
    return results
