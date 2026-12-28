#!/usr/bin/env bash
set -uo pipefail
source "${HORUS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}/tools/demo-lib.sh"
c1=$((run % 90 + 10)); once=$((1100 + c1)); big=$((300000 + c1 * 100)); small=$((3300 + c1))
later="$(weekday_in 3)"; first="$(weekday_in 6)"
signin rohan 'Rohan-demo-1'
from="$(api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Everyday") | .accountId')"
[[ -n "$from" && "$from" != null ]] || die "Rohan's Everyday account not found (http $http)"
balance() { api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Everyday") | .balance.amountMinor'; }
plan_of() { api "$edge/v1/payments/standing-instructions" | jq -c --argjson a "$1" '[.data[]? | select(.amount.amountMinor == $a)][0] // {}'; }
new_payee() { # key minor date [recurrence json]
  api -H "Idempotency-Key: lc-$run-$1" -d "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"$from\",\"amount\":$(money "$2"),\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},\"reference\":\"Later $1\",\"requestedExecutionDate\":\"$3\"${4:+,\"recurrence\":$4}}" "$edge/v1/payments" | jq -r '.paymentId // empty'
}
monthly='{"frequency":"MONTHLY","interval":1,"count":12}'
b0="$(balance)"

step "1. A transfer for $later to a payee that is not saved"
ida="$(new_payee once "$once" "$later")"
s="$(waitfor "${ida:-x}" 60 '.status == "PENDING_AUTH" or .scheduledFor != null')"
expect "the bank asks for the code" "$(jq -r .status <<<"$s")" PENDING_AUTH "${ida:-none}"
expect "before the code no money has moved" "$(balance)" "$b0"
sign "$ida"
s="$(waitfor "${ida:-x}" 60 '.status == "PENDING" and .scheduledFor != null')"
expect "after the code it waits for its day" "$(jq -r '"\(.status) \(.scheduledFor)"' <<<"$s")" "PENDING $later" "${ida:-none}"

step "2. A plan of S\$$((big / 100)) from $first"
idb="$(new_payee big "$big" "$first" "$monthly")"
s="$(waitfor "${idb:-x}" 60 '.status == "PENDING_AUTH"')"
expect "the bank asks for the code at set-up" "$(jq -r .status <<<"$s")" PENDING_AUTH "${idb:-none}"
echo "  info  the plan is listed as: $(plan_of "$big" | jq -r '.status // "none"') before the code (not checked, #775)"
expect "before the code no money has moved" "$(balance)" "$b0"
sign "$idb"
waitfor "${idb:-x}" 60 '.status == "PENDING" and .scheduledFor != null' >/dev/null
sleep 5
s="$(status "$idb")"
expect "after the code it waits and the code is not asked again" "$(jq -r .status <<<"$s")" PENDING "$(jq -c '{status,scheduledFor}' <<<"$s")"
p="$(plan_of "$big")"; id_b="$(jq -r '.instructionId // empty' <<<"$p")"
expect "the plan is listed, its first payment next" "$(jq -r '"\(.status) \(.nextOccurrence) \(.nextRun)"' <<<"$p")" "ACTIVE 1 $first" "$id_b"
expect "after the code no money has moved either" "$(balance)" "$b0"
api -X POST -H "Idempotency-Key: lc-$run-stop-b" "$edge/v1/payments/standing-instructions/$id_b:stop" >/dev/null
expect "stop answers" "$http" 200

step "3. A plan of S\$$((small / 100)) to a payee that is not saved"
idc="$(new_payee small "$small" "$first" "$monthly")"
s="$(waitfor "${idc:-x}" 60 '.status == "PENDING_AUTH"')"
expect "the code is asked for from the first cent" "$(jq -r .status <<<"$s")" PENDING_AUTH "${idc:-none}"
sign "$idc"
waitfor "${idc:-x}" 60 '.status == "PENDING" and .scheduledFor != null' >/dev/null
expect "no money has moved" "$(balance)" "$b0"
id_c="$(plan_of "$small" | jq -r '.instructionId // empty')"
api -X POST -H "Idempotency-Key: lc-$run-stop-c" "$edge/v1/payments/standing-instructions/$id_c:stop" >/dev/null
api -X POST -H "Idempotency-Key: lc-$run-cancel" "$edge/v1/payments/${ida:-x}:cancel" >/dev/null
demo_finish
