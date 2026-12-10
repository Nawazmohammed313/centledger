"""Tests for the invoice parser — synthetic invoices only."""

from app.matcher import LedgerEntryRef, match_invoice
from app.parser import parse_csv, parse_text

SAMPLE_TEXT = """Invoice # INV-2026-0042
From: Acme Supplies Ltd
Date: 2026-01-15
Subscription: sub_9f2c41aa77
Total: $99.00
"""


def test_parse_text_extracts_all_fields():
    parsed = parse_text(SAMPLE_TEXT)
    assert parsed.invoice_number == "INV-2026-0042"
    assert parsed.vendor == "Acme Supplies Ltd"
    assert parsed.amount_cents == 9900
    assert parsed.currency == "USD"
    assert parsed.invoice_date == "2026-01-15"
    assert parsed.subscription_id == "sub_9f2c41aa77"
    assert parsed.is_complete


def test_parse_text_missing_amount_is_an_exception_not_a_guess():
    parsed = parse_text("Invoice # INV-1\nFrom: Acme\nDate: 2026-01-15\n")
    assert parsed.amount_cents is None
    assert "missing_amount" in parsed.exceptions
    assert not parsed.is_complete


def test_parse_empty_document():
    parsed = parse_text("   ")
    assert "empty_document" in parsed.exceptions


def test_parse_csv_rows_and_bad_rows():
    csv_text = (
        "invoice_number,vendor,amount,currency,date,subscription_id\n"
        "INV-1,Acme,29.00,USD,2026-01-01,sub_aaaa\n"
        "INV-2,Acme,not-a-number,USD,2026-01-02,sub_bbbb\n"
        ",Acme,10.00,USD,2026-01-03,sub_cccc\n"
    )
    rows = parse_csv(csv_text)
    assert len(rows) == 3
    assert rows[0].amount_cents == 2900 and rows[0].is_complete
    assert "invalid_amount" in rows[1].exceptions
    assert "missing_invoice_number" in rows[2].exceptions


def test_exact_match_and_amount_mismatch():
    parsed = parse_text(SAMPLE_TEXT)
    entries = [LedgerEntryRef("INV-2026-0042", 9900, "USD", "posting-1")]
    assert match_invoice(parsed, entries).matched
    assert match_invoice(parsed, entries).matched_posting_id == "posting-1"
    wrong = match_invoice(parsed, [LedgerEntryRef("INV-2026-0042", 9800, "USD")])
    assert not wrong.matched
    assert "amount_mismatch" in wrong.reason


def test_no_ledger_entry_is_an_exception():
    parsed = parse_text(SAMPLE_TEXT)
    result = match_invoice(parsed, [])
    assert not result.matched
    assert result.reason == "no_ledger_entry_for_invoice_number"
