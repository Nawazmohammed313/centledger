#!/usr/bin/env python3
"""Measure the invoice-parser service locally and print a results block.

Honest measurement only: starts nothing, assumes the parser is already
running at PARSER_URL (default http://localhost:8000), sends N real
HTTP requests against the synthetic sample invoice, and reports the
latency distribution it actually observed. Paste the output into
docs/load-test-results.md with the date and hardware. No Java/API
numbers are produced by this script — see docs/load-test-notes.md.
"""
import json
import os
import statistics
import sys
import time
import urllib.request

URL = os.environ.get("PARSER_URL", "http://localhost:8000")
N = int(os.environ.get("N", "200"))
PAYLOAD = json.dumps({
    "text": "Invoice # INV-2026-0042\nFrom: Acme Supplies Ltd\nDate: 2026-01-15\n"
            "Subscription: sub_9f2c41aa77\nTotal: $99.00\n"
}).encode()


def one() -> float:
    req = urllib.request.Request(
        URL + "/parse/text", data=PAYLOAD,
        headers={"Content-Type": "application/json"}, method="POST")
    start = time.perf_counter()
    with urllib.request.urlopen(req, timeout=10) as resp:
        resp.read()
        assert resp.status == 200
    return (time.perf_counter() - start) * 1000.0


def main() -> int:
    latencies = [one() for _ in range(N)]
    latencies.sort()
    def pct(p: float) -> float:
        return latencies[min(N - 1, int(p / 100 * N))]
    print(f"parser: POST /parse/text  n={N}  url={URL}")
    print(f"  mean={statistics.mean(latencies):.1f} ms  median={statistics.median(latencies):.1f} ms")
    print(f"  p90={pct(90):.1f} ms  p99={pct(99):.1f} ms  max={latencies[-1]:.1f} ms")
    print(f"  throughput~{1000 / statistics.mean(latencies):.1f} req/s (sequential client)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
