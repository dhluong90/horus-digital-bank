#!/usr/bin/env bash
# Overseas payments, the part reachable at the edge today (#333, #334, #335):
#   1. Satish asks for a firm rate to send USD 1,000 by SWIFT and sees the fee for each way of paying it (OUR, SHA, BEN).
#   2. He asks for a rate to pay an Indian mobile number by PayNow and sees the country's one-payment cap (demo value S$1,000.00).
#   3. A rate for more than the cap is refused with CORRIDOR_CAP_EXCEEDED, so nothing is quoted past what can be sent.
# Corridor caps, fees and purposes are DEMO VALUES from the payments profile; the real levels are the product owner's decision.
# The order and tracking read (payments service, /api/v2) are exercised by the service tests. The payment process now carries the overseas
# beneficiary (#334, #335, tested end to end in its OverseasPaymentFlowTest); placing the order at the edge needs the BFF route (#338).
# Needs `make demo` running (edge 8080, Keycloak 8180), curl and jq.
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
quote() { # key paymentType country currency amountMinor -> quote json
  api -H "Idempotency-Key: m6-$run-$1" -d "{\"paymentType\":\"$2\",\"debtorAccount\":{\"accountId\":\"$from\"},\"country\":\"$3\",\
\"creditAmount\":{\"currency\":\"$4\",\"amountMinor\":$5}}" "$edge/v1/payments/fx-quotes"
}

q="$(quote a SG_SWIFT_OUT US USD 100000)"
[[ -n "$(echo "$q" | jq -r '.quoteId // empty')" ]] || fail "no SWIFT quote: $q"
[[ "$(echo "$q" | jq '.feeOptions | length')" -ge 1 ]] || fail "SWIFT quote shows no fee: $q"
echo "OK: 1 SWIFT  USD 1,000.00 quoted at $(echo "$q" | jq -r .rate), fees $(echo "$q" | jq -c '[.feeOptions[] | {chargeBearer, total: .total.amountMinor}]')"

q="$(quote b SG_XB_PAYNOW IN INR 5000000)"
[[ -n "$(echo "$q" | jq -r '.quoteId // empty')" ]] || fail "no PayNow quote: $q"
echo "OK: 2 PayNow INR 50,000.00 quoted, converted $(echo "$q" | jq -c .convertedAmount), valid until $(echo "$q" | jq -r .expiresAt)"

q="$(quote c SG_XB_PAYNOW IN INR 99999900)"
[[ "$(echo "$q" | jq -r .code)" == CORRIDOR_CAP_EXCEEDED ]] || fail "cap not enforced: $q"
echo "OK: 3 cap    a rate over the corridor cap is refused with CORRIDOR_CAP_EXCEEDED"
