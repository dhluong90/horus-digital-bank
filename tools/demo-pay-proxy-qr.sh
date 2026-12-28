#!/usr/bin/env bash
# Pay a PayNow proxy and a scanned SGQR through the gateway (#437), entered at the edge like the app:
#   1. proxy: Satish checks Tan Wei Ming's PayNow mobile number (+6591112222) and pays S$25.00.
#   2. QR:    Satish checks a scanned SGQR, pays the amount the QR fixes, and the status read shows type SGQR;
#             a different amount ends REJECTED with QR_AMOUNT_MISMATCH. The built-in QR is Kopi Corner Pte Ltd (UEN 201912345K, seeded
#             in the hub simulator), S$12.50 fixed, no reference. Set DEMO_QR_PAYLOAD and DEMO_QR_AMOUNT_MINOR to use another.
# Needs `make demo` running (edge 8080, Keycloak 8180), curl and jq. Both payees are new (not saved, or a scanned code), so each payment waits for
# the code and is signed with the demo code, as in tools/demo-step-up.sh.
set -euo pipefail
edge="${EDGE_URL:-http://localhost:8080}"
jar="$(mktemp)"; trap 'rm -f "$jar"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
api() { # the edge takes 10 commands a minute: on 429 curl waits the seconds the answer names and repeats with the same key
  local t; t="$(mktemp)"; curl -sS --retry 5 -b "$jar" -H 'Content-Type: application/json' "$@" -o "$t"; cat "$t"; rm -f "$t"; }

curl -sS -c "$jar" -o /dev/null -H 'Content-Type: application/json' \
  -d "{\"username\":\"satish\",\"password\":\"${DEMO_USER_PASSWORD:-Satish-demo-1}\"}" "$edge/v1/sessions"
from="$(api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Everyday") | .accountId')"
[[ -n "$from" ]] || fail "Satish's Everyday account not found"
run="$(date +%s)"
code="${IAM_STEP_UP_SIMULATED_CODE:-246810}"
sign() { # paymentId: signs with Face ID (the demo verifier takes the demo code)
  local c tok
  c="$(api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"action\":\"PAYMENT_ORDER_SIGN\",\"method\":\"PASSKEY\",\"binding\":{\"paymentId\":\"$1\"}}" "$edge/v1/payments/step-ups" | jq -r .challengeId)"
  tok="$(api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"proof\":\"$code\"}" "$edge/v1/payments/step-ups/$c/verify" | jq -r .stepUpToken)"
  api -o /dev/null -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/$1/step-up"
}
await() { # paymentId seconds -> final status; the app asks for the code first: sign once
  local signed=0 st
  for _ in $(seq 1 "$2"); do
    s="$(api "$edge/v1/payments/$1")"; st="$(echo "$s" | jq -r .status)"
    if [[ "$st" == PENDING_AUTH && $signed == 0 ]]; then sign "$1"; signed=1; sleep 1; continue; fi
    [[ "$st" != PENDING && "$st" != PENDING_AUTH ]] && { echo "$s"; return; }; sleep 1
  done
  fail "payment $1 still pending after $2 s"
}
check() { # key lookupJsonBody -> lookupId (the name check; the payment process confirms it when the payment is made)
  local id; id="$(api -H "Idempotency-Key: pq-$run-$1" -d "$2" "$edge/v1/payments/proxy-lookups" | jq -r .lookupId)"
  [[ "$id" == pxl_* ]] || fail "name check failed"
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
qr="${DEMO_QR_PAYLOAD:-00020101021226370009SG.PAYNOW010120210201912345K03010520400005303702540512.505802SG5919KOPI CORNER PTE LTD6009Singapore63044A40}"
amount="${DEMO_QR_AMOUNT_MINOR:-1250}"
lookup="$(check b "{\"method\":\"SGQR\",\"qrPayload\":\"$qr\"}")"
pay() { # key amountMinor -> paymentId
  api -H "Idempotency-Key: pq-$run-$1" -d "{\"type\":\"SGQR\",\"fromAccountId\":\"$from\",\"lookupId\":\"$2\",\"qrPayload\":\"$qr\",\
\"amount\":{\"currency\":\"SGD\",\"amountMinor\":$3}}" "$edge/v1/payments" | jq -r .paymentId
}
id="$(pay q "$lookup" "$amount")"; [[ "$id" == pmt_* ]] || fail "QR payment not accepted"
s="$(await "$id" 60)"
[[ "$(echo "$s" | jq -r .status)" == COMPLETED ]] || fail "QR payment: $(echo "$s" | jq -c '{status,reasonCode}')"
[[ "$(echo "$s" | jq -r .type)" == SGQR ]] || fail "QR payment reads back as $(echo "$s" | jq -r .type), not SGQR"
echo "OK: 2 QR     $id paid the amount the QR fixes, COMPLETED, status shows SGQR"
lookup="$(check c "{\"method\":\"SGQR\",\"qrPayload\":\"$qr\"}")"
id="$(pay m "$lookup" "$((amount + 100))")"; [[ "$id" == pmt_* ]] || fail "QR payment not accepted"
s="$(await "$id" 60)"
[[ "$(echo "$s" | jq -r '"\(.status) \(.reasonCode)"')" == "REJECTED QR_AMOUNT_MISMATCH" ]] || fail "QR mismatch: $(echo "$s" | jq -c '{status,reasonCode}')"
echo "OK: 3 QR amount mismatch  $id REJECTED QR_AMOUNT_MISMATCH, nothing sent"
