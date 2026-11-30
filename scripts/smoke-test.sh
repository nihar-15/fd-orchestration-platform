#!/usr/bin/env bash
#
# Walks the eleven mandatory scenarios against a running pair of services and
# prints what came back. Automated equivalents live in MandatoryScenariosE2ETest.
#
#   ./scripts/smoke-test.sh
#   APP_PORT=18080 BANK_PORT=18081 ./scripts/smoke-test.sh
set -uo pipefail

HOST=127.0.0.1
APP_PORT="${APP_PORT:-8080}"
BANK_PORT="${BANK_PORT:-8081}"
BASE="http://$HOST:$APP_PORT"
CLIENT_ID="${CLIENT_ID:-retail-app}"

# A fresh run id keeps idempotency keys unique, so the script can be run twice.
RUN_ID="${RUN_ID:-$(date +%s)}"

pass=0
fail=0

post() { # key amount tenure
  curl -s -o /tmp/fd-smoke-body.json -w "%{http_code}" \
    -X POST "$BASE/v1/deposits" \
    -H 'Content-Type: application/json' \
    -H "Idempotency-Key: $1" \
    -H "X-Client-Id: $CLIENT_ID" \
    -d "{\"customerRef\":\"CUST-1001\",\"sourceAccount\":\"501234567890\",\"amount\":$2,\"tenureMonths\":${3:-12}}"
}

body() { cat /tmp/fd-smoke-body.json; echo; }

check() { # description expected actual
  if [[ "$2" == "$3" ]]; then
    echo "  PASS  $1 (HTTP $3)"
    pass=$((pass + 1))
  else
    echo "  FAIL  $1 (expected HTTP $2, got $3)"
    fail=$((fail + 1))
  fi
}

echo "Deposit Service smoke test against $BASE"
echo "========================================================"

echo
echo "[1] Normal success, amount 25000"
code=$(post "smoke-$RUN_ID-success" 25000); check "created" 201 "$code"; body

echo
echo "[2] Same request again - must replay, not create a second deposit"
code=$(post "smoke-$RUN_ID-success" 25000); check "replayed" 200 "$code"; body

echo
echo "[3] Business failure, amount 13"
code=$(post "smoke-$RUN_ID-failed" 13); check "rejected by bank" 200 "$code"; body

echo
echo "[4] Amount 999 - bank sleeps 5s, read timeout is 2s"
start=$(date +%s)
code=$(post "smoke-$RUN_ID-pending" 999)
echo "  (took $(( $(date +%s) - start ))s)"
check "pending" 202 "$code"; body

echo
echo "[5] Retrying the 999 deposit - must find the recorded SUCCESS"
code=$(post "smoke-$RUN_ID-pending" 999); check "resolved to success" 200 "$code"; body

echo
echo "[6] Amount 500 - bank answers 503"
code=$(post "smoke-$RUN_ID-unavail" 500); check "bank unavailable" 503 "$code"; body

echo
echo "[7] Five consecutive technical failures open the circuit breaker"
echo "    NOTE: step 6 already put one failure in the 5-call window, so the"
echo "          breaker is expected to open one attempt earlier here."
for i in 1 2 3 4 5; do
  code=$(post "smoke-$RUN_ID-cb-$i" 500)
  echo "      attempt $i -> HTTP $code ($(grep -o '"code":"[A-Z_]*"' /tmp/fd-smoke-body.json | head -1))"
done
code=$(post "smoke-$RUN_ID-cb-6" 500)
check "further calls rejected by the breaker" 503 "$code"
grep -q 'CIRCUIT_OPEN' /tmp/fd-smoke-body.json \
  && echo "  PASS  breaker reported CIRCUIT_OPEN" && pass=$((pass + 1)) \
  || { echo "  FAIL  expected CIRCUIT_OPEN"; fail=$((fail + 1)); }
body
echo "  (the breaker stays open for 30s; waiting it out)"
sleep 31

echo
echo "[8] Invalid tenure"
code=$(post "smoke-$RUN_ID-tenure" 25000 3); check "validation error" 400 "$code"; body

echo
echo "[9] Missing Idempotency-Key"
code=$(curl -s -o /tmp/fd-smoke-body.json -w "%{http_code}" \
  -X POST "$BASE/v1/deposits" -H 'Content-Type: application/json' \
  -H "X-Client-Id: $CLIENT_ID" \
  -d '{"customerRef":"CUST-1001","sourceAccount":"501234567890","amount":25000,"tenureMonths":12}')
check "missing header" 400 "$code"; body

echo
echo "[10] Unknown transaction reference"
code=$(curl -s -o /tmp/fd-smoke-body.json -w "%{http_code}" "$BASE/v1/deposits/FD0000000000000000ff")
check "not found" 404 "$code"; body

echo
echo "[11] Full account numbers must not appear in the logs"
LOG_DIR="${LOG_DIR:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/.run}"
if [[ -f "$LOG_DIR/orchestrator.log" ]]; then
  hits=$(grep -c "501234567890" "$LOG_DIR/orchestrator.log" || true)
  masked=$(grep -c '\*\*\*\*7890' "$LOG_DIR/orchestrator.log" || true)
  if [[ "$hits" == "0" ]]; then
    echo "  PASS  no full account numbers in the log ($masked masked references present)"
    pass=$((pass + 1))
  else
    echo "  FAIL  found $hits occurrences of the raw account number"
    fail=$((fail + 1))
  fi
else
  echo "  SKIP  $LOG_DIR/orchestrator.log not found (services not started by start-all.sh)"
fi

echo
echo "========================================================"
echo "passed: $pass   failed: $fail"
[[ "$fail" == "0" ]] || exit 1
