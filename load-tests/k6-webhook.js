// centledger load test (k6) — webhook + ledger read path, synthetic only.
// Run: k6 run load-tests/k6-webhook.js   (API must be running locally)
// This script measures; it does not assert a p99. Targets are in
// docs/load-test-notes.md. Results go in docs/load-test-results.md —
// only numbers actually measured on a run are recorded there.
//
// The webhook call uses a fixed test payload; without a valid Stripe
// signature the API returns 400, which still exercises the HTTP +
// verification path. For an end-to-end signed run, set STRIPE_WEBHOOK
// test keys and generate signatures with the Stripe CLI (see runbook).
//
// Authenticated reads (ledger entries page, subscriptions page) need a
// JWT: set JWT_TOKEN. When it is absent those checks are skipped and a
// warning is printed — they are never silently counted as passes.
import http from 'k6/http';
import { check, sleep } from 'k6';

export const options = {
  stages: [
    { duration: '30s', target: 20 },
    { duration: '1m', target: 50 },
    { duration: '30s', target: 0 },
  ],
  thresholds: {
    http_req_failed: ['rate<0.01'],
  },
};

const API = __ENV.API || 'http://localhost:8080';
const TOKEN = __ENV.JWT_TOKEN || '';

function authHeaders() {
  const headers = { 'Content-Type': 'application/json' };
  if (TOKEN) {
    headers['Authorization'] = `Bearer ${TOKEN}`;
  }
  return { headers };
}

export function setup() {
  const health = http.get(`${API}/actuator/health/readiness`);
  if (health.status !== 200) {
    throw new Error(`readiness is ${health.status} — is the stack up? (docker compose up -d)`);
  }
  if (!TOKEN) {
    console.warn('JWT_TOKEN is not set: authenticated ledger/subscription checks are skipped.');
  }
}

const UNSIGNED_WEBHOOK_PAYLOAD = JSON.stringify({
  id: 'evt_test_load_001',
  type: 'invoice.payment_succeeded',
  created: 1765000000,
  data: { object: { id: 'in_test_load_001', amount_paid: 2900 } },
});

export default function () {
  const roll = Math.random();
  if (roll < 0.4) {
    // Unsigned webhook: 400 exercises the verification path. A 200 here
    // would mean signature verification is not running — fail loudly.
    const res = http.post(`${API}/api/v1/webhooks/stripe`, UNSIGNED_WEBHOOK_PAYLOAD, {
      headers: { 'Content-Type': 'application/json', 'Stripe-Signature': 't=0,v1=invalid' },
    });
    check(res, { 'unsigned webhook rejected (400)': (r) => r.status === 400 });
  } else if (roll < 0.7 && TOKEN) {
    // Cursor-paginated ledger entries (the hot audit-trail read path).
    const first = http.get(`${API}/api/v1/ledger/entries/page?limit=50`, authHeaders());
    check(first, { 'ledger entries page 200': (r) => r.status === 200 });
    if (first.status === 200) {
      const next = first.json('nextCursor');
      if (next) {
        const second = http.get(
          `${API}/api/v1/ledger/entries/page?limit=50&cursor=${encodeURIComponent(next)}`,
          authHeaders()
        );
        check(second, { 'ledger entries page 2 200': (r) => r.status === 200 });
      }
    }
  } else if (TOKEN) {
    const res = http.get(`${API}/api/v1/subscriptions/page?limit=50`, authHeaders());
    check(res, { 'subscriptions page 200': (r) => r.status === 200 });
  } else {
    const health = http.get(`${API}/actuator/health`);
    check(health, { 'health is 200': (r) => r.status === 200 });
  }
  sleep(0.5);
}
