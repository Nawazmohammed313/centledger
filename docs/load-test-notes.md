# Load-test notes

How to reproduce every number in `load-test-results.md`. No number
in this repo is claimed without a method and a date.

## What is measured, what is not

- **Measured (Dec 2026):** the Python invoice-parser service, over
  real HTTP, with `load-tests/measure-parser.py`. See
  `load-test-results.md` for the numbers.
- **Not yet measured:** the Java API under load. The k6 script
  `load-tests/k6-webhook.js` is provided and runnable
  (`k6 run load-tests/k6-webhook.js`), but no Java API load run has
  been done in this environment (no JDK/Docker here to run the stack
  under load). Do not quote Java API latency or throughput figures
  from this repo until a run is recorded in `load-test-results.md`.

## Targets (not results)

These are the numbers a load run should be judged against; they are
design targets, not measurements:

| Endpoint | Target |
|---|---|
| `GET /actuator/health` | p99 < 50 ms, local |
| `POST /api/v1/webhooks/stripe` (verified, duplicate) | p99 < 300 ms, local |
| `POST /api/v1/ledger/postings` | p99 < 300 ms, local |
| Invoice-parser `POST /parse/text` | p99 < 50 ms, local (measured — see results) |

Targets are local, single-machine, synthetic-data numbers. They are
not production SLAs.

## Reproducing the parser measurement

```bash
cd invoice-parser
python -m venv /tmp/cl-venv && /tmp/cl-venv/bin/pip install -r requirements.txt
/tmp/cl-venv/bin/uvicorn app.main:app --host 127.0.0.1 --port 8000 &
N=500 PARSER_URL=http://127.0.0.1:8000 python3 ../load-tests/measure-parser.py
```

The script sends sequential `POST /parse/text` requests with the
synthetic invoice in `load-tests/measure-parser.py` and prints
mean / median / p90 / p99 / max and sequential throughput. Record
the date, hardware (`nproc`, memory), uvicorn worker count (1, the
default) and the exact output in `load-test-results.md`.

## Reproducing a Java API load run (when a JDK + Docker are available)

```bash
docker compose up --build -d
./scripts/seed.sql   # via psql, see README
k6 run load-tests/k6-webhook.js
```

Record the k6 summary (http_req_duration p99, http_req_failed,
iterations/s), the machine, and the date. Until then, the Java API
section of `load-test-results.md` stays "not yet measured".

### Dec 2026: the extended k6 script (ADR-0009), still unrun

`load-tests/k6-webhook.js` was extended in Dec 2026: an
unsigned-webhook 400 check (signature verification must reject bad
signatures even under load), cursor-page walks on the ledger entries
and subscription endpoints (the hot read paths), and a setup
readiness check that polls `/actuator/health/readiness` before the
run. Authenticated checks skip with a warning when `JWT_TOKEN` is
not set, rather than failing silently. None of this has been run —
there is no JDK/Docker in this environment to run it against. The
script is syntax-checked (`node --check`) only; the first real run
still belongs in `load-test-results.md` with the date, hardware, and
k6 version recorded.
