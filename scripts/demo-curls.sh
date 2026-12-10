#!/usr/bin/env bash
# centledger 2-minute demo. Requires: docker compose up, seed.sql loaded.
# Auth: signs in as demo-owner against the local demo issuer
# (POST /auth/demo/login) and uses that token. Override with a token
# of your own: TOKEN=<jwt> ./scripts/demo-curls.sh
# The invoice-parser calls need no auth.
set -euo pipefail
API="${API:-http://localhost:8080}"
PARSER="${PARSER:-http://localhost:8000}"
OWNER_PASSWORD="${DEMO_PASSWORD_DEMO_OWNER:-Demo-Owner-2026!}"

if [ -z "${TOKEN:-}" ]; then
  echo "== sign in as demo-owner (demo issuer, local only) =="
  TOKEN=$(curl -s -X POST "$API/auth/demo/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"demo-owner\",\"password\":\"$OWNER_PASSWORD\"}" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')
  echo "token acquired (${#TOKEN} chars)"
fi

echo "== health =="
curl -s "$API/actuator/health"; echo
curl -s "$PARSER/health"; echo

echo "== unauthenticated call is 401 =="
curl -s -o /dev/null -w '%{http_code}\n' "$API/api/v1/subscriptions"

echo "== parse a synthetic invoice =="
curl -s -X POST "$PARSER/parse/text" -H 'Content-Type: application/json' \
  -d '{"text": "Invoice # INV-2026-0042\nFrom: Acme Supplies Ltd\nDate: 2026-01-15\nTotal: $99.00\n"}'; echo

echo "== parse the synthetic CSV =="
curl -s -X POST "$PARSER/parse/csv" -H 'Content-Type: application/json' \
  --data-binary @- <<'JSON'
{"csv": "invoice_number,vendor,amount,currency,date,subscription_id\nINV-2026-0042,Acme Supplies Ltd,99.00,USD,2026-01-15,sub_9f2c41aa77\n"}
JSON
echo

echo "== list subscriptions =="
curl -s "$API/api/v1/subscriptions" -H "Authorization: Bearer $TOKEN"; echo

echo "== create a subscription on the growth plan =="
curl -s -X POST "$API/api/v1/subscriptions" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"planCode": "growth"}'; echo

echo "== record metered usage (idempotent — re-run it, total does not double) =="
curl -s -X POST "$API/api/v1/usage" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"subscriptionId": "00000000-0000-0000-0000-000000000000", "metric": "api_calls", "quantity": 120, "idempotencyKey": "demo-usage-1"}'; echo

echo "== verify the ledger hash chain =="
curl -s "$API/api/v1/ledger/verify-chain" -H "Authorization: Bearer $TOKEN"; echo

echo "== wrong-role check: demo-reader cannot create a subscription (expect 403) =="
READER_TOKEN=$(curl -s -X POST "$API/auth/demo/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"demo-reader\",\"password\":\"${DEMO_PASSWORD_DEMO_READER:-Demo-Reader-2026!}\"}" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')
curl -s -o /dev/null -w '%{http_code}\n' -X POST "$API/api/v1/subscriptions" \
  -H "Authorization: Bearer $READER_TOKEN" \
  -H 'Content-Type: application/json' -d '{"planCode": "growth"}'
