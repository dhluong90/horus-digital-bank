#!/usr/bin/env bash
# Customer step-up on a S$1,000.00 payment (#409, ADR-0010), entered at the edge like the app:
#   1. confirmed: Satish pays Lim Mei Ling at DBS S$1,000.00. The pay-step-up rule set asks him to confirm, the payment waits in
#                 PENDING_AUTH, he confirms with Face ID (the demo verifier takes the demo code), and the payment is signed and sent.
#   2. expired:   the same payment, left unconfirmed. When the window passes the order expires and the payment ends REJECTED
#                 with STEP_UP_EXPIRED; the daily limit is released.
# Needs `make demo` running (edge 8080, Keycloak 8180), curl and jq. The window is 5 minutes (STEP_UP_TIMEOUT, default PT5M):
# to see step 2 quickly start the stack with `STEP_UP_TIMEOUT=PT20S make demo`, then run this with STEP_UP_WAIT=60.
set -euo pipefail
edge="${EDGE_URL:-http://localhost:8080}"
code="${IAM_STEP_UP_SIMULATED_CODE:-246810}"
wait_s="${STEP_UP_WAIT:-330}"
jar="$(mktemp)"; trap 'rm -f "$jar"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
api() { curl -sS -b "$jar" -H 'Content-Type: application/json' "$@"; }

curl -sS -c "$jar" -o /dev/null -H 'Content-Type: application/json' \
  -d "{\"username\":\"satish\",\"password\":\"${DEMO_USER_PASSWORD:-Satish-demo-1}\"}" "$edge/v1/sessions"
from="$(api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Everyday") | .accountId')"
[[ -n "$from" ]] || fail "Satish's Everyday account not found"
run="$(date +%s)"

pay() { # key -> paymentId (retries when the edge answers 429 after the many commands of the step before)
  local out id
  for _ in 1 2 3 4; do
    out="$(pay_once "$1")"; id="$(echo "$out" | jq -r '.paymentId // empty' 2>/dev/null || true)"
    [[ -n "$id" ]] && { echo "$id"; return; }; sleep 20
  done
  echo "$out"
}
pay_once() { # key -> response body
  api -H "Idempotency-Key: $1" -d "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"$from\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":100000},\
\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},\"reference\":\"Step-up demo\"}" \
    "$edge/v1/payments"
}
status() { api "$edge/v1/payments/$1"; }
# The same S$1,000.00 to the same beneficiary is a repeat on every run after the first (and in step 2): the app warns first, and the
# customer confirms it (as in demo-m6). Answer the warning if there is one; the payment then goes on to the step-up.
answer_repeat() { # paymentId key
  local s
  for _ in $(seq 1 30); do
    s="$(status "$1")"
    [[ "$(echo "$s" | jq -r '.status')" == PENDING_AUTH ]] && return 0
    if [[ "$(echo "$s" | jq -r '.duplicate != null')" == true ]]; then
      api -H "Idempotency-Key: $2" -d '{"confirmed":true}' "$edge/v1/payments/$1/duplicate-answer" >/dev/null; return 0
    fi
    sleep 1
  done
}
await() { # paymentId seconds -> final status
  for _ in $(seq 1 $(( ($2 + 1) / 2 ))); do
    s="$(status "$1")"; [[ "$(echo "$s" | jq -r .status)" != PENDING && "$(echo "$s" | jq -r .status)" != PENDING_AUTH ]] && { echo "$s"; return; }; sleep 2
  done
  fail "payment $1 still pending after $2 s"
}

# 1. Confirmed with Face ID.
id="$(pay "su-$run-a")"; [[ "$id" == pmt_* ]] || fail "payment not accepted"
answer_repeat "$id" "su-$run-d1"
# Wait for the payment to ask for the confirmation first, so the commands below do not burn the edge's commands-per-minute limit on 409s.
for _ in $(seq 1 30); do [[ "$(status "$id" | jq -r .status)" == PENDING_AUTH ]] && break; sleep 1; done
challenge="$(api -H "Idempotency-Key: su-$run-c" -d "{\"action\":\"PAYMENT_ORDER_SIGN\",\"method\":\"PASSKEY\",\"binding\":{\"paymentId\":\"$id\"}}" \
  "$edge/v1/payments/step-ups" | jq -r .challengeId)"
if [[ "$challenge" != sup_* ]]; then
  # A payment that never waits for confirmation was refused before: say why. The usual cause is an own limit left lowered by tools/demo-m2.sh
  # (a raise waits 24 hours by design), which only `make demo-reset` clears.
  now="$(status "$id")"; echo "payment $id ended: $(echo "$now" | jq -r '"\(.status) \(.reasonCode // "")"')" >&2
  [[ "$(echo "$now" | jq -r '.reasonCode // empty')" == LIMIT_EXCEEDED ]] && echo "The payment was refused by a limit. If tools/demo-m2.sh ran on this stack, it left Satish's own SG_FAST limit at S\$30.00 (a raise waits 24 hours): run 'make demo-reset' and start this script again." >&2
  fail "no step-up challenge"
fi
token="$(api -H "Idempotency-Key: su-$run-v" -d "{\"proof\":\"$code\"}" "$edge/v1/payments/step-ups/$challenge/verify" | jq -r .stepUpToken)"
[[ "$token" == sut_* ]] || fail "step-up not verified"
# The payment reaches PENDING_AUTH a moment after it starts; until then the answer is 409 PAYMENT_NOT_PENDING.
for _ in $(seq 1 30); do
  http="$(api -o /dev/null -w '%{http_code}' -H "Idempotency-Key: su-$run-s" -d "{\"stepUpToken\":\"$token\"}" "$edge/v1/payments/$id/step-up")"
  [[ "$http" == 202 ]] && break; sleep 1
done
[[ "$http" == 202 ]] || fail "the approval was not delivered ($http)"
s="$(await "$id" 90)"
[[ "$(echo "$s" | jq -r .status)" == COMPLETED ]] || fail "confirmed payment: $(echo "$s" | jq -c '{status,reasonCode}')"
echo "OK: 1 confirmed  $id S\$1,000.00 signed with Face ID and sent, COMPLETED"

# 2. Left too long.
id="$(pay "su-$run-b")"; [[ "$id" == pmt_* ]] || fail "payment not accepted"
answer_repeat "$id" "su-$run-d2"
s="$(await "$id" "$wait_s")"
[[ "$(echo "$s" | jq -r '"\(.status) \(.reasonCode)"')" == "REJECTED STEP_UP_EXPIRED" ]] || fail "expired payment: $(echo "$s" | jq -c '{status,reasonCode}')"
echo "OK: 2 expired    $id not confirmed in time, REJECTED STEP_UP_EXPIRED, nothing sent"
