#!/usr/bin/env bash
# The money path through the layers, entered at the edge (the only published port).
#   sign in:   edge -> customer-bff -> Keycloak, session in Redis
#   transfer:  edge -> payments-bff -> payment-process -> payments -> ledger -> core-mock
set -euo pipefail
edge="${EDGE_URL:-http://localhost:8080}"
jar="$(mktemp)"; trap 'rm -f "$jar" "$jar.session"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
api() { curl -sS -b "$jar" -H 'Content-Type: application/json' "$@"; }

# 1. Sign in as Satish; the browser holds only the opaque cookie.
code="$(curl -sS -c "$jar" -o "$jar.session" -w '%{http_code}' -H 'Content-Type: application/json' \
  -d "{\"username\":\"satish\",\"password\":\"${DEMO_USER_PASSWORD:-Satish-demo-1}\"}" "$edge/v1/sessions")"
[[ "$code" == 201 ]] || fail "sign in answered $code"
grep -q hb_session "$jar" || fail "no session cookie"
echo "OK: signed in as $(jq -r .displayName "$jar.session") (cookie set, HttpOnly)"
[[ "$(curl -s -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' -d '{"username":"satish","password":"wrong"}' "$edge/v1/sessions")" == 401 ]] && echo "OK: wrong password is 401"
[[ "$(curl -s -o /dev/null -w '%{http_code}' "$edge/v1/accounts")" == 401 ]] && echo "OK: accounts without a token or cookie is 401"

accounts() { api "$edge/v1/accounts"; }
balance() { accounts | jq -r --arg n "$1" '.data[] | select(.name==$n) | .availableBalance.amountMinor'; }
from="$(accounts | jq -r '.data[] | select(.name=="Everyday") | .accountId')"
to="$(accounts | jq -r '.data[] | select(.name=="Savings") | .accountId')"
[[ -n "$from" && -n "$to" ]] || fail "Satish's accounts not found"
e0="$(balance Everyday)"; s0="$(balance Savings)"
echo "Balances before: Everyday $e0, Savings $s0 (minor units)"

pay() { # key amountMinor
  api -H "Idempotency-Key: $1" -d "{\"type\":\"OWN_TRANSFER\",\"fromAccountId\":\"$from\",\"toAccountId\":\"$to\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":$2},\"reference\":\"smoke\"}" "$edge/v1/payments"
}
wait_done() { # paymentId
  for _ in $(seq 1 30); do
    st="$(api "$edge/v1/payments/$1")"
    [[ "$(echo "$st" | jq -r .status)" != PENDING ]] && { echo "$st"; return; }
    sleep 1
  done
  fail "payment $1 still pending"
}

# 2. S$200 transfer completes and the balances move.
key="smoke-$(date +%s)-ok"
first="$(pay "$key" 20000)"; echo "$first" | jq -c .
id="$(echo "$first" | jq -r .paymentId)"
done_="$(wait_done "$id")"; echo "$done_" | jq -c .
[[ "$(echo "$done_" | jq -r .status)" == COMPLETED ]] || fail "transfer did not complete"
e1="$(balance Everyday)"; s1="$(balance Savings)"
[[ "$e1" == $((e0 - 20000)) && "$s1" == $((s0 + 20000)) ]] || fail "balances did not move: $e1 / $s1"
echo "OK: COMPLETED, Everyday $e0 -> $e1, Savings $s0 -> $s1"

# 3. Same Idempotency-Key and body returns the same payment, once.
replay="$(pay "$key" 20000)"
[[ "$(echo "$replay" | jq -r .paymentId)" == "$id" ]] || fail "replay returned a different payment"
[[ "$(balance Everyday)" == "$e1" ]] || fail "replay moved money again"
echo "OK: replay returned $id and moved nothing"

# 4. S$3,500 is over the daily limit: rejected by the rule, no hold placed.
bad="$(pay "smoke-$(date +%s)-limit" 350000)"
badid="$(echo "$bad" | jq -r .paymentId)"
rej="$(wait_done "$badid")"; echo "$rej" | jq -c .
[[ "$(echo "$rej" | jq -r .status)/$(echo "$rej" | jq -r .reasonCode)" == REJECTED/LIMIT_EXCEEDED ]] || fail "over-limit transfer not rejected by the rule"
[[ "$(balance Everyday)" == "$e1" && "$(balance Savings)" == "$s1" ]] || fail "balances changed on a rejected payment"
[[ "$(balance Everyday)" == "$(accounts | jq -r '.data[] | select(.name=="Everyday") | .balance.amountMinor')" ]] || fail "a hold was placed (available differs from booked)"
echo "OK: REJECTED LIMIT_EXCEEDED, balances unchanged, no hold"

# 5. Process and System paths are not routed at the edge (T-02).
[[ "$(api -o /dev/null -w '%{http_code}' "$edge/process/v1/payments/$id")" == 404 ]] && echo "OK: /process/v1 is 404 at the edge"
echo "SMOKE PASSED"
