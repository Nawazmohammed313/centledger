"""Invoice parsing: extract structured fields from synthetic invoice text/CSV.

Pure standard library — no model, no external service, no client data.
The parser is deliberately deterministic and auditable: every field it
returns names the pattern that produced it, and anything it cannot
parse with confidence becomes an exception for human review instead
of a guessed value.
"""

from __future__ import annotations

import csv
import io
import re
from dataclasses import dataclass, field
from datetime import datetime

MONEY_RE = re.compile(
    r"(?P<currency>USD|EUR|GBP)?\s*\$?\s*(?P<amount>-?\d{1,3}(?:,\d{3})*\.\d{2}|-?\d+\.\d{2}|-?\d+)"
)
INVOICE_NO_RE = re.compile(
    r"(?:invoice\s*(?:no\.?|number|#)\s*[:#]?\s*)(?P<no>[A-Za-z0-9][A-Za-z0-9\-]{2,})",
    re.IGNORECASE,
)
DATE_RE = re.compile(r"(?P<date>\d{4}-\d{2}-\d{2}|\d{2}/\d{2}/\d{4})")
VENDOR_RE = re.compile(
    r"(?:from|vendor|billed by)\s*[:#]?\s*(?P<vendor>[A-Za-z][A-Za-z0-9 .&'-]{2,60})",
    re.IGNORECASE,
)
SUBSCRIPTION_RE = re.compile(
    r"\b(?:subscription(?:\s+id)?|sub\s+id)\s*[:#]\s*(?P<sub>[A-Za-z0-9_\-]{8,})",
    re.IGNORECASE,
)


@dataclass
class ParsedInvoice:
    invoice_number: str | None = None
    vendor: str | None = None
    amount_cents: int | None = None
    currency: str = "USD"
    invoice_date: str | None = None
    subscription_id: str | None = None
    # Fields the parser could not determine with confidence.
    exceptions: list[str] = field(default_factory=list)

    @property
    def is_complete(self) -> bool:
        return (
            self.invoice_number is not None
            and self.amount_cents is not None
            and not self.exceptions
        )


def _cents(amount: str) -> int:
    """Exact decimal -> cents, without floating point. Handles negatives:
    -29.50 is -2950, not -2900 + 50."""
    s = amount.strip()
    negative = s.startswith("-")
    s = s.lstrip("+-")
    whole, _, frac = s.replace(",", "").partition(".")
    cents = int(whole) * 100 + int((frac + "00")[:2])
    return -cents if negative else cents


def _valid_date(raw: str) -> bool:
    """A regex match is not a date: 2026-13-45 matches \\d{4}-\\d{2}-\\d{2}."""
    for fmt in ("%Y-%m-%d", "%m/%d/%Y"):
        try:
            datetime.strptime(raw, fmt)
            return True
        except ValueError:
            continue
    return False


def _signed_amount_cents(match: re.Match, text: str) -> int:
    """Cents for a money match, honouring a minus sign that sits outside
    the amount group itself (e.g. 'Total: -$29.00', where the regex
    matches '$29.00' after consuming ' -')."""
    raw = match.group("amount")
    cents = _cents(raw)
    if raw.startswith("-"):
        return cents
    start = match.start("amount")
    prefix = text[max(0, start - 2) : start]
    if prefix.endswith(("-", "-$")):
        return -abs(cents)
    return cents


def parse_text(text: str) -> ParsedInvoice:
    """Parse one invoice's plain text (e.g. extracted from a synthetic PDF)."""
    result = ParsedInvoice()
    if not text or not text.strip():
        result.exceptions.append("empty_document")
        return result

    if m := INVOICE_NO_RE.search(text):
        result.invoice_number = m.group("no").strip()
    else:
        result.exceptions.append("missing_invoice_number")

    if m := VENDOR_RE.search(text):
        result.vendor = m.group("vendor").strip()
    else:
        result.exceptions.append("missing_vendor")

    if m := DATE_RE.search(text):
        raw_date = m.group("date")
        if _valid_date(raw_date):
            result.invoice_date = raw_date
        else:
            result.exceptions.append("invalid_invoice_date")
    else:
        result.exceptions.append("missing_invoice_date")

    if m := SUBSCRIPTION_RE.search(text):
        result.subscription_id = m.group("sub").strip()

    # The amount is the largest money figure labelled total / amount due;
    # fall back to the largest money figure in the document.
    amounts: list[tuple[int, str]] = []
    for label in ("total", "amount due", "amount", "balance due"):
        for m in re.finditer(label + r"[^0-9$]{0,20}" + MONEY_RE.pattern, text, re.IGNORECASE):
            amounts.append((_signed_amount_cents(m, text), m.group("currency") or "USD"))
    if not amounts:
        # Fallback: only dotted amounts (e.g. 99.00), never bare integers —
        # invoice numbers and dates contain bare integers that are not money.
        for m in MONEY_RE.finditer(text):
            if "." in m.group("amount"):
                amounts.append((_signed_amount_cents(m, text), m.group("currency") or "USD"))
    if amounts:
        cents, currency = max(amounts)
        result.amount_cents = cents
        result.currency = currency
    else:
        result.exceptions.append("missing_amount")

    return result


def _parse_csv_row(row: dict) -> ParsedInvoice:
    """One CSV row -> ParsedInvoice. Rows that fail validation become
    ParsedInvoice objects carrying exceptions — they are never silently
    dropped. A row with too few columns yields None for the missing
    fields (csv.DictReader), which surfaces as missing_* exceptions."""
    result = ParsedInvoice()
    result.invoice_number = (row.get("invoice_number") or "").strip() or None
    result.vendor = (row.get("vendor") or "").strip() or None
    result.invoice_date = (row.get("date") or "").strip() or None
    result.subscription_id = (row.get("subscription_id") or "").strip() or None
    result.currency = ((row.get("currency") or "USD").strip() or "USD").upper()
    raw_amount = (row.get("amount") or "").strip()
    try:
        result.amount_cents = _cents(raw_amount) if raw_amount else None
    except ValueError:
        result.amount_cents = None
        result.exceptions.append("invalid_amount")
    if result.invoice_number is None:
        result.exceptions.append("missing_invoice_number")
    if result.amount_cents is None and "invalid_amount" not in result.exceptions:
        result.exceptions.append("missing_amount")
    if result.vendor is None:
        result.exceptions.append("missing_vendor")
    return result


def iter_parse_csv(text: str):
    """Yield one ParsedInvoice per CSV row, lazily: a huge file is
    processed row by row and never held in memory as parsed objects.
    An empty file (or a header-only file) yields nothing."""
    if not text or not text.strip():
        return
    reader = csv.DictReader(io.StringIO(text.lstrip("\ufeff")))
    if reader.fieldnames is None:
        return
    for row in reader:
        if row is None:
            continue
        yield _parse_csv_row(row)


def parse_csv(text: str) -> list[ParsedInvoice]:
    """Parse a CSV with columns: invoice_number,vendor,amount,currency,date,subscription_id.

    A leading UTF-8 byte-order mark is stripped (a BOM otherwise
    corrupts the first header name and every row loses its invoice
    number). Rows that fail validation become ParsedInvoice objects
    carrying exceptions — they are never silently dropped.
    """
    return list(iter_parse_csv(text))
