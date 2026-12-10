#!/usr/bin/env bash
# centledger chaos / failure tests (ADR-0009, docs/chaos-tests.md).
# Local docker compose stack only. Never run against a shared environment.
# Usage: ./scripts/chaos-test.sh [all|kafka|redis|postgres]
# Each scenario stops a dependency, asserts the documented behaviour,
# then restores it. The script always tries to restore the stack on exit.
set -euo pipefail

COMPOSE="docker compose"
BASE="${BASE_URL:-http://localhost:8080}"
SCENARIO="${1:-all}"

pass() { echo "  PASS: $1"; }
fail() { echo "  FAIL: $1" >&2; exit 1; }

wait_for() { # wait_for <seconds> <url>
  local deadline=$((SECONDS + $1)) url="$2"
  while (( SECONDS < deadline )); do
    if curl -fsS -o /dev/null "$url" 2>/dev/null; then return 0; fi
    sleep 2
  done
  return 1
}

outbox_unpublished() {
  docker compose exec -T postgres psql -U centledger -d centledger -tA \
    -c "SELECT count(*) FROM outbox_events WHERE published_at IS NULL;" 2>/dev/null | tr -d '[:space:]'
}

restore() {
  echo "--- restoring stack ---"
  $COMPOSE start postgres redis kafka api 2>/dev/null || true
  wait_for 120 "$BASE/actuator/health/readiness" || echo "WARNING: api did not become ready after restore"
}
trap restore EXIT

echo "--- preconditions ---"
curl -fsS -o /dev/null "$BASE/actuator/health/readiness" \
  || fail "api is not ready — run 'docker compose up -d' first"
echo "api is ready; outbox unpublished: $(outbox_unpublished)"

scenario_kafka() {
  echo "=== Kafka down: webhook handling must keep working, events wait in the outbox ==="
  $COMPOSE stop kafka
  sleep 3
  # An unsigned webhook is rejected (400) before any Kafka involvement —
  # the verification path must not depend on the broker.
  code=$(curl -sS -o /dev/null -w "%{http_code}" -X POST "$BASE/api/v1/webhooks/stripe" \
    -H "Content-Type: application/json" -H "Stripe-Signature: t=0,v1=invalid" \
    -d '{"id":"evt_test_chaos","type":"invoice.payment_succeeded","created":1765000000,"data":{"object":{"id":"in_test_chaos"}}}' || true)
  [ "$code" = "400" ] \
    && pass "webhook verification still rejects bad signatures while Kafka is down" \
    || fail "webhook returned $code while Kafka is down (expected 400)"
  $COMPOSE start kafka
  wait_for 60 "$BASE/actuator/health/readiness" || fail "api did not recover after Kafka returned"
  for _ in $(seq 1 30); do
    [ "$(outbox_unpublished)" = "0" ] && break
    sleep 2
  done
  [ "$(outbox_unpublished)" = "0" ] \
    && pass "outbox drained after Kafka returned (no event lost)" \
    || fail "outbox did not drain: $(outbox_unpublished) rows unpublished"
}

scenario_redis() {
  echo "=== Redis down: idempotency falls back to Postgres, balance reads compute directly ==="
  $COMPOSE stop redis
  sleep 3
  # Health must stay UP: Redis is a cache, not a readiness dependency
  # for correctness (idempotency and balances fall back to Postgres).
  curl -fsS -o /dev/null "$BASE/actuator/health" \
    && pass "health stays UP with Redis down (cache fail-open by design)" \
    || fail "health reports DOWN with Redis down"
  $COMPOSE start redis
  wait_for 60 "$BASE/actuator/health/readiness" || fail "api did not recover after Redis returned"
  pass "stack recovered after Redis returned"
}

scenario_postgres() {
  echo "=== Postgres down: readiness must fail, webhook must fail closed (Stripe will retry) ==="
  $COMPOSE stop postgres
  sleep 5
  if curl -fsS -o /dev/null "$BASE/actuator/health/readiness" 2>/dev/null; then
    fail "readiness still reports UP with Postgres down"
  else
    pass "readiness reports DOWN with Postgres down (pod leaves rotation)"
  fi
  $COMPOSE start postgres
  wait_for 120 "$BASE/actuator/health/readiness" || fail "api did not recover after Postgres returned"
  pass "stack recovered after Postgres returned"
}

case "$SCENARIO" in
  all) scenario_kafka; scenario_redis; scenario_postgres ;;
  kafka) scenario_kafka ;;
  redis) scenario_redis ;;
  postgres) scenario_postgres ;;
  *) echo "usage: $0 [all|kafka|redis|postgres]" >&2; exit 2 ;;
esac
echo "ALL SCENARIOS PASSED"
