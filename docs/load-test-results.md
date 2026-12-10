# Load-test results — measured numbers only

Date of runs: 2026-12-10 (UTC; 2026-12-09 evening EST).
Hardware: Linux VM, `nproc` 4, ~8 GB RAM, 1.5 shared CPU / 6 GB
shared memory per the runtime limits. Parser run with a single
uvicorn worker; client and server on the same machine (localhost),
sequential requests — so throughput is a lower bound, not a
concurrency result.

## Invoice-parser — POST /parse/text (measured)

Script: `load-tests/measure-parser.py`. Payload: the synthetic
invoice `INV-2026-0042`, Acme Supplies Ltd, $99.00 (see the script).

| Run | n | mean | median | p90 | p99 | max | Sequential throughput |
|---|---|---|---|---|---|---|---|
| 2026-12-10 04:17 UTC | 200 | 1.4 ms | 1.1 ms | 1.6 ms | 7.5 ms | 33.7 ms | ~713 req/s |
| 2026-12-10 04:17 UTC | 500 | 1.0 ms | 0.9 ms | 1.2 ms | 1.5 ms | 33.3 ms | ~1,023 req/s |

Notes: the p99/max in the first run include first-request warm-up
(the max in both runs is the first request, ~33 ms). These are
local, synthetic, single-client numbers — not a production claim.

## Invoice-parser tests (measured)

`cd invoice-parser && python -m pytest -q` — **6 passed in 0.02 s**
(2026-12-10, venv with the pinned `requirements.txt`).

## Java API — not yet measured

No Java API load run has been done in this environment: no JDK,
Maven or Docker were available here, so the stack could not be run
under load. The k6 script `load-tests/k6-webhook.js` is provided;
its first real run must be recorded here with date, hardware and
the k6 summary before any Java latency/throughput figure is quoted.

## Java unit/integration tests — not yet run locally

Same constraint: `mvn test` could not be run here (no JDK/Maven).
The tests in `src/test/java/com/centledger/` are written to run in
CI (`.github/workflows/ci.yml`, Java 21, Postgres + Redis services).
CI has not been run yet — the repository has not been pushed anywhere
(see README). Do not claim "CI passing" until a CI run exists.
