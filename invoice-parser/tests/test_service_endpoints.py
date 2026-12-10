"""Service endpoints: liveness/readiness, Prometheus metrics, and the
input size limit (ADR-0008).

These tests use FastAPI's TestClient (in-process, no network, no
server process). The parsing/matching behaviour itself is covered by
test_parser.py and test_parser_edge_cases.py.
"""

from __future__ import annotations

from fastapi.testclient import TestClient

from app.main import MAX_INPUT_CHARS, app

client = TestClient(app)


def test_health_liveness() -> None:
    r = client.get("/health")
    assert r.status_code == 200
    assert r.json() == {"status": "ok", "service": "centledger-invoice-parser"}


def test_health_ready() -> None:
    r = client.get("/health/ready")
    assert r.status_code == 200
    body = r.json()
    assert body["status"] == "ok"
    assert body["ready"] is True


def test_metrics_counts_requests() -> None:
    client.post("/parse/text", json={"text": "Invoice INV-1 $49.99"})
    r = client.get("/metrics")
    assert r.status_code == 200
    assert "centledger_parser_requests_total" in r.text
    assert 'endpoint="/parse/text",outcome="ok"' in r.text
    # Prometheus text exposition, not JSON.
    assert r.headers["content-type"].startswith("text/plain")


def test_metrics_counts_errors() -> None:
    huge = "x" * (MAX_INPUT_CHARS + 1)
    r = client.post("/parse/text", json={"text": huge})
    assert r.status_code == 413
    metrics = client.get("/metrics").text
    assert 'endpoint="/parse/text",outcome="error"' in metrics


def test_parse_text_oversize_is_413() -> None:
    huge = "x" * (MAX_INPUT_CHARS + 1)
    r = client.post("/parse/text", json={"text": huge})
    assert r.status_code == 413
    assert "character parser limit" in r.json()["detail"]


def test_parse_csv_oversize_is_413() -> None:
    huge = "x" * (MAX_INPUT_CHARS + 1)
    r = client.post("/parse/csv", json={"csv": huge})
    assert r.status_code == 413


def test_parse_text_at_limit_is_accepted() -> None:
    # Exactly at the limit: not oversize. (Content is meaningless; the
    # parser returns an incomplete invoice with exceptions, not an error.)
    text = "x" * MAX_INPUT_CHARS
    r = client.post("/parse/text", json={"text": text})
    assert r.status_code == 200
