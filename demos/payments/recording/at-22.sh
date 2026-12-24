#!/usr/bin/env bash
# Acceptance case AT-22: "Family allowance" is offered and paid under the limits the bank's settings give it (../SCRIPT.md, AT-22).
# Needs a freshly reset demo stack: its limit for the day counts from zero. Prints one PASS or FAIL line per check.
set -uo pipefail
cd "$(dirname "$0")/../../.." || exit 1
# shellcheck source=../../../tools/demo-lib.sh
. tools/demo-lib.sh
profile=profiles/bank-a/profile.yaml

step "The new type"
open_session
api "$edge/v1/payments/methods" > "$work/methods.json"
expect "the app offers Family allowance" "$(jq -r '[.data[]? | select(.type == "FAMILY_ALLOWANCE")][0].available // empty' "$work/methods.json")" true
if tools/apply-profile.sh --check "$profile" >"$work/profile.txt" 2>&1; then ok "the bank's settings file passes its checks" "$profile"; else bad "the bank's settings file passes its checks" "$(tail -2 "$work/profile.txt")"; fi

allowance() { # key amountMinor -> final status and reason
  local lookup id s
  lookup="$(api -H "Idempotency-Key: at22-n-$run-$1" -d '{"method":"PAYNOW_MOBILE","value":"+6591112222"}' "$edge/v1/payments/proxy-lookups" | jq -r '.lookupId // empty')"
  id="$(api -H "Idempotency-Key: at22-$run-$1" -d "{\"type\":\"FAMILY_ALLOWANCE\",\"fromAccountId\":\"$from\",\"lookupId\":\"$lookup\",\"amount\":$(money "$2")}" "$edge/v1/payments" | tee "$work/pay.json" | jq -r '.paymentId // empty')"
  [[ -n "$id" ]] || { jq -r '.code // "no answer"' "$work/pay.json"; return; }
  s="$(finish "$id")"; brief "$s"
}
step "Its limits: S\$500.00 for one payment, S\$2,000.00 a day"
expect "S\$500.00 is sent" "$(allowance a 50000)" COMPLETED
expect "S\$600.00 is over the limit for one payment" "$(allowance b 60000)" "REJECTED PER_PAYMENT_LIMIT_EXCEEDED"
expect "S\$400.00 is sent" "$(allowance c 40000)" COMPLETED
expect "S\$490.00 is sent" "$(allowance d 49000)" COMPLETED
expect "S\$480.00 is sent" "$(allowance e 48000)" COMPLETED
expect "S\$470.00 is over the limit for the day" "$(allowance f 47000)" "REJECTED LIMIT_EXCEEDED"
demo_finish
