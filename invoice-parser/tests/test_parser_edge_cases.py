"""Edge-case tests for the invoice parser and matcher — synthetic data only."""

from app.matcher import LedgerEntryRef, match_all, match_invoice
from app.parser import _cents, iter_parse_csv, parse_csv, parse_text

HEADER = "invoice_number,vendor,amount,currency,date,subscription_id\n"


def test_negative_total_is_a_credit_not_a_missing_amount():
    parsed = parse_text(
        "Invoice # INV-2026-0100\nFrom: Acme Supplies Ltd\nDate: 2026-01-15\n"
        "Subscription: sub_9f2c41aa77\nTotal: -$29.00\n"
    )
    assert parsed.amount_cents == -2900
    assert parsed.is_complete


def test_negative_amount_cents_arithmetic():
    assert _cents("-29.50") == -2950
    assert _cents("-29.00") == -2900
    assert _cents("1,000.00") == 100000
    assert _cents("0.01") == 1


def test_invalid_calendar_date_is_an_exception():
    parsed = parse_text("Invoice # INV-2026-0101\nFrom: Acme\nDate: 2026-13-45\nTotal: $10.00\n")
    assert parsed.invoice_date is None
    assert "invalid_invoice_date" in parsed.exceptions
    assert not parsed.is_complete


def test_us_date_format_parses():
    parsed = parse_text("Invoice # INV-2026-0102\nFrom: Acme\nDate: 01/15/2026\nTotal: $10.00\n")
    assert parsed.invoice_date == "01/15/2026"


def test_empty_csv_returns_no_rows():
    assert parse_csv("") == []
    assert parse_csv("   \n") == []


def test_header_only_csv_returns_no_rows():
    assert parse_csv(HEADER) == []


def test_bom_csv_parses():
    rows = parse_csv("\ufeff" + HEADER + "INV-1,Acme,29.00,USD,2026-01-01,sub_aaaa\n")
    assert len(rows) == 1
    assert rows[0].invoice_number == "INV-1"
    assert rows[0].amount_cents == 2900
    assert rows[0].is_complete


def test_malformed_rows_become_exceptions_not_crashes():
    csv_text = (
        HEADER
        + "INV-1,Acme,29.00,USD,2026-01-01,sub_aaaa\n"
        + "INV-2,Acme\n"  # too few columns: amount/vendor/date missing
        + "INV-3,Acme,not-a-number,USD,2026-01-03,sub_cccc\n"
        + ",,,USD,,\n"  # empty row
    )
    rows = parse_csv(csv_text)
    assert len(rows) == 4
    assert rows[0].is_complete
    assert "missing_amount" in rows[1].exceptions
    assert "invalid_amount" in rows[2].exceptions
    assert "missing_invoice_number" in rows[3].exceptions
    assert "missing_amount" in rows[3].exceptions


def test_csv_negative_amount_row():
    rows = parse_csv(HEADER + "INV-9,Acme,-29.00,USD,2026-01-01,sub_aaaa\n")
    assert rows[0].amount_cents == -2900


def test_csv_lowercase_currency_is_normalised():
    rows = parse_csv(HEADER + "INV-1,Acme,29.00,usd,2026-01-01,sub_aaaa\n")
    assert rows[0].currency == "USD"


def test_iter_parse_csv_streams_row_by_row():
    rows = [f"INV-{i},Acme,10.00,USD,2026-01-01,sub_{i}" for i in range(5000)]
    gen = iter_parse_csv(HEADER + "\n".join(rows) + "\n")
    first = next(gen)
    assert first.invoice_number == "INV-0"
    rest = list(gen)
    assert len(rest) == 4999
    assert rest[-1].invoice_number == "INV-4999"


def test_currency_mismatch_is_named_not_amount_mismatch():
    parsed = parse_text(
        "Invoice # INV-2026-0042\nFrom: Acme Supplies Ltd\nDate: 2026-01-15\n"
        "Subscription: sub_9f2c41aa77\nTotal: $99.00\n"
    )
    result = match_invoice(parsed, [LedgerEntryRef("INV-2026-0042", 9900, "EUR", "posting-1")])
    assert not result.matched
    assert "currency_mismatch" in result.reason
    assert "EUR" in result.reason


def test_one_cent_mismatch_is_an_exception():
    parsed = parse_text(
        "Invoice # INV-2026-0042\nFrom: Acme Supplies Ltd\nDate: 2026-01-15\n"
        "Subscription: sub_9f2c41aa77\nTotal: $99.00\n"
    )
    result = match_invoice(parsed, [LedgerEntryRef("INV-2026-0042", 9899, "USD", "posting-1")])
    assert not result.matched
    assert "amount_mismatch" in result.reason
    assert "9899" in result.reason


def test_duplicate_invoice_number_matches_ledger_entry_once():
    parsed = parse_text(
        "Invoice # INV-2026-0042\nFrom: Acme Supplies Ltd\nDate: 2026-01-15\n"
        "Subscription: sub_9f2c41aa77\nTotal: $99.00\n"
    )
    entries = [LedgerEntryRef("INV-2026-0042", 9900, "USD", "posting-1")]
    results = match_all([parsed, parsed], entries)
    assert results[0].matched
    assert not results[1].matched
    assert "duplicate_invoice_number" in results[1].reason


def test_match_all_counts_matched_and_exceptions():
    parsed = parse_text(
        "Invoice # INV-2026-0042\nFrom: Acme Supplies Ltd\nDate: 2026-01-15\n"
        "Subscription: sub_9f2c41aa77\nTotal: $99.00\n"
    )
    entries = [LedgerEntryRef("INV-2026-0042", 9900, "USD", "posting-1")]
    results = match_all([parsed], entries)
    assert len(results) == 1 and results[0].matched
    assert match_all([], entries) == []
