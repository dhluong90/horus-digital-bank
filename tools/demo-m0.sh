#!/usr/bin/env bash
# Milestone 0 of the payment hub wiring (#274): an own transfer goes payment-process -> payments -> payment-hub-acl
# (simulated hub) and back, and nothing moves money in this bank's own ledger.
#   1. settled:   the hub accepts and settles; the process completes on the settled event
#   2. rejected:  the hub refuses at submission (AC04); the limit reservation is released and the case is rejected
#   3. lost:      the hub never pushes the final status; the hub wait queries it once and completes, never resubmits
#   4. pending:   the hub stands in (end of day) and answers PDNG; the order waits, then settles when the window closes
# Needs `make demo` running (edge 8080, payment-process 8081, payment-hub-acl 8092, Keycloak 8180), curl and jq.
set -euo pipefail
edge="${EDGE_URL:-http://localhost:8080}"
process="${PAYMENT_PROCESS_URL:-http://localhost:8081}"
hub="${PAYMENT_HUB_ACL_URL:-http://localhost:8092}"
kc="${KEYCLOAK_URL:-http://localhost:8180}/realms/horus-bank/protocol/openid-connect/token"
jar="$(mktemp)"; trap 'rm -f "$jar"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }

# Satish's accounts, read at the edge as the channel sees them.
curl -sS -c "$jar" -o /dev/null -H 'Content-Type: application/json' \
  -d "{\"username\":\"satish\",\"password\":\"${DEMO_USER_PASSWORD:-Satish-demo-1}\"}" "$edge/v1/sessions"
accounts="$(curl -sS -b "$jar" "$edge/v1/accounts")"
from="$(echo "$accounts" | jq -r '.data[] | select(.name=="Everyday") | .accountId')"
to="$(echo "$accounts" | jq -r '.data[] | select(.name=="Savings") | .accountId')"
[[ -n "$from" && -n "$to" ]] || fail "Satish's accounts not found"

# The channel's service client reads cases for Satish (headers, until #456); starting a payment takes a token the BFF exchanged for
# Satish's own (ADR-0011): the process takes the customer from that token and refuses a header that names another. The demo client scripts the simulated hub.
token() { curl -sS -d grant_type=client_credentials -d "client_id=$1" -d "client_secret=$2" "$kc" | jq -r .access_token; }
bff="$(token payments-bff-svc "${PAYMENTS_BFF_SVC_SECRET:-horus-payments-bff-svc-demo}")"
acl="$(token acl-demo "${ACL_DEMO_CLIENT_SECRET:-horus-acl-demo}")"
[[ "$bff" != null && "$acl" != null ]] || fail "no service token"
hubcall() { curl -sS -H "Authorization: Bearer $acl" -H 'Content-Type: application/json' "$@"; }
script() { [[ "$(hubcall -o /dev/null -w '%{http_code}' -d "$1" "$hub/hub/v1/simulator/scripts")" == 204 ]] || fail "script refused"; }
hubstatus() { hubcall "$hub/hub/v1/payment-orders/$1" | jq -r '.hubStatus // "none"'; }
run="$(date +%s)"

exchanged() { # a fresh, single-use start token for Satish, as the payments BFF gets it from Keycloak (RFC 8693)
  local sub
  sub="$(curl -sS -d grant_type=password -d client_id=customer-bff -d "client_secret=${CUSTOMER_BFF_CLIENT_SECRET:-horus-customer-bff-demo}" \
    -d username=satish -d "password=${DEMO_USER_PASSWORD:-Satish-demo-1}" "$kc" | jq -r .access_token)"
  curl -sS "$kc" -d grant_type=urn:ietf:params:oauth:grant-type:token-exchange -d client_id=payments-bff-svc \
    -d "client_secret=${PAYMENTS_BFF_SVC_SECRET:-horus-payments-bff-svc-demo}" --data-urlencode "subject_token=$sub" \
    -d subject_token_type=urn:ietf:params:oauth:token-type:access_token -d requested_token_type=urn:ietf:params:oauth:token-type:access_token \
    -d audience=payment-process --data-urlencode 'scope=svc:payment.start tenant' | jq -r .access_token
}
start() { # endToEndId amountMinor -> paymentId
  curl -sS -H "Authorization: Bearer $(exchanged)" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: m0-$1" -d "{\"paymentType\":\"INTERNAL_TRANSFER\",\"debtorAccountId\":\"$from\",\"creditorAccountId\":\"$to\",\
\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":$2},\"remittanceInformation\":{\"unstructured\":\"M0 demo\"},\"endToEndId\":\"$1\"}" \
    "$process/process/v1/payments" | jq -r .paymentId
}
case_() { curl -sS -H "Authorization: Bearer $bff" -H 'X-Tenant-Id: bank-a' -H 'X-Customer-Id: C-1001' "$process/process/v1/payments/$1"; }
await() { # paymentId seconds -> final case
  for _ in $(seq 1 "$2"); do
    c="$(case_ "$1")"; [[ "$(echo "$c" | jq -r .status)" != PENDING ]] && { echo "$c"; return; }; sleep 1
  done
  fail "payment $1 still pending after $2 s"
}
outcome() { echo "$1" | jq -r '"\(.status)\(if .reasonCode then " " + .reasonCode else "" end)"'; }

# 1. Settled: ACTC at submission, then ACCP, ACSP and ACSC as hub events.
e="M0${run}A"; id="$(start "$e" 2000)"; c="$(await "$id" 60)"
[[ "$(outcome "$c")" == COMPLETED ]] || fail "settled case: $(outcome "$c")"
echo "OK: 1 settled    $id COMPLETED, hub $(hubstatus "$e")"

# 2. Rejected: the hub refuses at submission with AC04; the process releases the limit and rejects.
e="M0${run}B"; script "{\"endToEndId\":\"$e\",\"scenario\":\"REJECT_AT_SUBMIT\",\"isoReasonCode\":\"AC04\"}"
id="$(start "$e" 2100)"; c="$(await "$id" 60)"
[[ "$(outcome "$c")" == "REJECTED CREDITOR_ACCOUNT_CLOSED" ]] || fail "rejected case: $(outcome "$c")"
echo "OK: 2 rejected   $id REJECTED CREDITOR_ACCOUNT_CLOSED (AC04), refused by the hub at submission, limit reservation released"

# 3. Lost status: no push ever comes; after the status timeout the wait asks the hub once and completes.
e="M0${run}C"; script "{\"endToEndId\":\"$e\",\"scenario\":\"LOST_STATUS\"}"
t0="$(date +%s)"; id="$(start "$e" 2200)"; c="$(await "$id" 90)"
[[ "$(outcome "$c")" == COMPLETED ]] || fail "lost-status case: $(outcome "$c")"
echo "OK: 3 lost       $id COMPLETED by a status query after $(( $(date +%s) - t0 )) s, hub $(hubstatus "$e")"

# 4. Pending: the hub stands in and acknowledges PDNG; the order is not queried and settles when the window closes.
hubcall -o /dev/null -d '{"state":"STAND_IN","serviceLevels":["INSTANT"],"durationSeconds":300,"pendingAs":"ACK"}' "$hub/hub/v1/simulator/windows"
e="M0${run}D"; id="$(start "$e" 2300)"
for _ in $(seq 1 30); do [[ "$(hubstatus "$e")" == PDNG ]] && break; sleep 1; done
[[ "$(hubstatus "$e")" == PDNG ]] || fail "order $e not pending at the hub"
sleep 8; [[ "$(case_ "$id" | jq -r .status)" == PENDING ]] || fail "a PDNG order left the wait"
echo "    4 pending    $id waits while the hub says PDNG"
echo "    window closed, released $(hubcall -X DELETE "$hub/hub/v1/simulator/windows" | jq -r .released)"
c="$(await "$id" 60)"
[[ "$(outcome "$c")" == COMPLETED ]] || fail "pending case: $(outcome "$c")"
echo "OK: 4 pending    $id COMPLETED after PDNG then ACCP, hub $(hubstatus "$e")"
