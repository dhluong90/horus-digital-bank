#!/usr/bin/env bash
# Pay a PayNow proxy and a scanned SGQR through the gateway (#437), entered at the edge like the app:
#   1. proxy: Satish checks Tan Wei Ming's PayNow mobile number (+6591112222), confirms the name, pays S$25.00.
#   2. QR:    Satish checks a scanned SGQR (DEMO_QR_PAYLOAD, a payload the hub simulator can resolve), confirms the name and pays
#             the amount the QR fixes; a different amount ends REJECTED with QR_AMOUNT_MISMATCH.
# Needs `make demo` running (edge 8080, Keycloak 8180), curl and jq. A payment that needs step-up is signed as in tools/demo-step-up.sh.
set -euo pipefail
edge="${EDGE_URL:-http://localhost:8080}"
jar="$(mktemp)"; trap 'rm -f "$jar"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
api() { curl -sS -b "$jar" -H 'Content-Type: application/json' "$@"; }

curl -sS -c "$jar" -o /dev/null -H 'Content-Type: application/json' \
  -d "{\"username\":\"satish\",\"password\":\"${DEMO_USER_PASSWORD:-Satish-demo-1}\"}" "$edge/v1/sessions"
from="$(api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Everyday") | .accountId')"
[[ -n "$from" ]] || fail "Satish's Everyday account not found"
run="$(date +%s)"
await() { # paymentId seconds -> final status
  for _ in $(seq 1 "$2"); do
    s="$(api "$edge/v1/payments/$1")"; [[ "$(echo "$s" | jq -r .status)" != PENDING ]] && { echo "$s"; return; }; sleep 1
  done
  fail "payment $1 still pending after $2 s"
}
check() { # key lookupJsonBody -> lookupId (name check, then the customer confirms the name)
  local id; id="$(api -H "Idempotency-Key: pq-$run-$1" -d "$2" "$edge/v1/payments/proxy-lookups" | jq -r .lookupId)"
  [[ "$id" == pxl_* ]] || fail "name check failed"
  api -o /dev/null -H "Idempotency-Key: pq-$run-$1c" -X POST "$edge/v1/payments/proxy-lookups/$id:confirm"
  echo "$id"
}

# 1. A PayNow proxy.
lookup="$(check a '{"method":"PAYNOW_MOBILE","value":"+6591112222"}')"
id="$(api -H "Idempotency-Key: pq-$run-p" -d "{\"type\":\"PAYNOW_PROXY\",\"fromAccountId\":\"$from\",\"lookupId\":\"$lookup\",\
\"amount\":{\"currency\":\"SGD\",\"amountMinor\":2500},\"reference\":\"Lunch\"}" "$edge/v1/payments" | jq -r .paymentId)"
[[ "$id" == pmt_* ]] || fail "proxy payment not accepted"
s="$(await "$id" 60)"
[[ "$(echo "$s" | jq -r .status)" == COMPLETED ]] || fail "proxy payment: $(echo "$s" | jq -c '{status,reasonCode}')"
echo "OK: 1 proxy  $id S\$25.00 to the PayNow mobile number, COMPLETED"

# 2. A scanned SGQR.
qr="${DEMO_QR_PAYLOAD:-}"
[[ -n "$qr" ]] || { echo "SKIP: 2 QR  set DEMO_QR_PAYLOAD to a scanned SGQR payload"; exit 0; }
amount="${DEMO_QR_AMOUNT_MINOR:-1250}"
lookup="$(check b "{\"method\":\"SGQR\",\"qrPayload\":\"$qr\"}")"
pay() { # key amountMinor -> paymentId
  api -H "Idempotency-Key: pq-$run-$1" -d "{\"type\":\"SGQR\",\"fromAccountId\":\"$from\",\"lookupId\":\"$2\",\"qrPayload\":\"$qr\",\
\"amount\":{\"currency\":\"SGD\",\"amountMinor\":$3}}" "$edge/v1/payments" | jq -r .paymentId
}
id="$(pay q "$lookup" "$amount")"; [[ "$id" == pmt_* ]] || fail "QR payment not accepted"
s="$(await "$id" 60)"
[[ "$(echo "$s" | jq -r .status)" == COMPLETED ]] || fail "QR payment: $(echo "$s" | jq -c '{status,reasonCode}')"
echo "OK: 2 QR     $id paid the amount the QR fixes, COMPLETED"
lookup="$(check c "{\"method\":\"SGQR\",\"qrPayload\":\"$qr\"}")"
id="$(pay m "$lookup" "$((amount + 100))")"; [[ "$id" == pmt_* ]] || fail "QR payment not accepted"
s="$(await "$id" 60)"
[[ "$(echo "$s" | jq -r '"\(.status) \(.reasonCode)"')" == "REJECTED QR_AMOUNT_MISMATCH" ]] || fail "QR mismatch: $(echo "$s" | jq -c '{status,reasonCode}')"
echo "OK: 3 QR amount mismatch  $id REJECTED QR_AMOUNT_MISMATCH, nothing sent"
