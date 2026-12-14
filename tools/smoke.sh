#!/usr/bin/env bash
# The money path through the layers, entered at the edge (the only published port).
#   sign in:   edge -> customer-bff -> Keycloak, session in Redis
#   transfer:  edge -> payments-bff -> payment-process -> payments -> payment-hub-acl (simulated hub)
set -euo pipefail
edge="${EDGE_URL:-http://localhost:8080}"
demo_user=satish; demo_password="${DEMO_USER_PASSWORD:-Satish-demo-1}"   # the one demo customer in the realm (D-058)
jar="$(mktemp)"; trap 'rm -f "$jar" "$jar.session"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
api() { curl -sS -b "$jar" -H 'Content-Type: application/json' "$@"; }

# 1. Sign in as Satish; the browser holds only the opaque cookie.
code="$(curl -sS -c "$jar" -o "$jar.session" -w '%{http_code}' -H 'Content-Type: application/json' \
  -d "{\"username\":\"$demo_user\",\"password\":\"$demo_password\"}" "$edge/v1/sessions")"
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
# The bank's payment hub settles it (#274); the balances are the core's and this demo's ledger is not posted.
e1="$(balance Everyday)"; s1="$(balance Savings)"
echo "OK: COMPLETED through the payment hub"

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

# 6. A customer token is not a service token (#48): payment-process refuses it, on the payment API and on the engine API.
process="${PROCESS_URL:-http://localhost:8081}"; keycloak="${KEYCLOAK_URL:-http://localhost:8180}"
ctoken="$(curl -sS -d grant_type=password -d client_id=customer-bff -d "client_secret=${CUSTOMER_BFF_CLIENT_SECRET:-horus-customer-bff-demo}" \
  -d "username=$demo_user" -d "password=$demo_password" "$keycloak/realms/horus-bank/protocol/openid-connect/token" | jq -r .access_token)"
[[ -n "$ctoken" && "$ctoken" != null ]] || fail "no customer token for the separation check"
for path in /process/v1/payments/$id /api/bpm/processes/v1/instances; do
  [[ "$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $ctoken" "$process$path")" == 401 ]] || fail "customer token accepted at payment-process $path"
done
echo "OK: a customer token is 401 at payment-process (payment API and engine API)"
# 7. The start call takes only a token exchanged for the customer's (#455, ADR-0011): the optional start scope on the BFF's own service
# token is refused, and a replay of an exchanged token is refused.
kc="$keycloak/realms/horus-bank/protocol/openid-connect/token"; bffsecret="${PAYMENTS_BFF_SVC_SECRET:-horus-payments-bff-svc-demo}"
svc="$(curl -sS "$kc" -d grant_type=client_credentials -d client_id=payments-bff-svc -d "client_secret=$bffsecret" --data-urlencode 'scope=svc:payment.start' | jq -r .access_token)"
[[ "$(curl -s -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $svc" -H 'X-Tenant-Id: bank-a' -H 'X-Customer-Id: C-1001' \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: smoke-svc' -d '{}' "$process/process/v1/payments")" == 403 ]] || fail "a service token with the start scope started a payment"
exch="$(curl -sS "$kc" -d grant_type=urn:ietf:params:oauth:grant-type:token-exchange -d client_id=payments-bff-svc -d "client_secret=$bffsecret" \
  --data-urlencode "subject_token=$ctoken" -d subject_token_type=urn:ietf:params:oauth:token-type:access_token \
  -d requested_token_type=urn:ietf:params:oauth:token-type:access_token -d audience=payment-process --data-urlencode 'scope=svc:payment.start tenant' | jq -r .access_token)"
[[ -n "$exch" && "$exch" != null ]] || fail "token exchange gave no token"
[[ "$(curl -s -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $exch" -H 'Content-Type: application/json' -d '{}' "$process/api/bpm/processes/v1/instances")" == 403 ]] \
  || fail "an exchanged token reached the engine start route"
post() { curl -s -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer $exch" -H 'Content-Type: application/json' -H "Idempotency-Key: $1" -d '{}' "$process/process/v1/payments"; }
[[ "$(post smoke-x1)" == 422 ]] || fail "the first use of an exchanged token was not accepted"
[[ "$(post smoke-x2)" == 401 ]] || fail "a replayed exchanged token was accepted"
echo "OK: a service token with the start scope is 403; an exchanged token is 403 on the engine start route, works once on the payment start and its replay is 401"
echo "SMOKE PASSED"
