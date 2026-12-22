#!/usr/bin/env bash
# Milestone 3 of the payments goal (#317): bills, scheduled and repeating payments, and direct debits (eDDA), shown through the real edge
# and the payments BFF (the customer side) and the payments operator API (the bank side). One PASS or FAIL line per check.
#
#   1  pay a utility bill (SINGTEL) with a valid reference                       (#310)
#   2  pay the bank's own card (OWN-CARD) as a biller                             (#310)
#   3  a wrong reference is refused before it is sent, in plain words             (#310)
#   4  a payment dated on a Saturday waits (SCHEDULED) and is moved to a business day (#311)
#   5  on its day every check runs again: a payment is refused because the cap was lowered in between (#311)
#   6  the customer cancels a scheduled payment                                   (#311)
#   7  a repeating plan makes a standing instruction and a first order; skip, lower the amount, stop (#312)
#   8  the lists: billers, pay methods, scheduled payments, standing instructions
#   9  an eDDA request arrives from a biller and the customer approves it with step-up    (#313)
#  10  the customer cancels the eDDA and the next debit is refused                       (#314)
#  11  a debit under a mandate arrives as an advice and alerts the customer              (#313)
# Checks 9 to 11 need the mandate routes of the payments BFF. Until #313 and #314 are built the BFF answers 404 for them and the
# script prints SKIP for those three (they do not count as a pass or a fail). Set DEMO_STRICT=1 to make a SKIP a failure.
#
# Timing. The payments service runs on the system clock, not on the hub's simulator clock, so "the day arrives" is shown by moving the
# order's execution date to yesterday in the payments database (demo only); the activation job (every 30 seconds) then runs the order.
# The cap is lowered and raised again by two operators (maker-checker), so the stack is left as it was found.
#
# Expected today: this script encodes the behaviour the issues ask for. It fails on a stack built from a main that still has the service
# scope, bill screening and the recall fixes missing, and passes once they are merged.
#
# Needs `make demo-up` running (edge 8080, payments 8082 on 127.0.0.1, hub 8092, Keycloak 8180), curl, jq, openssl, python3, docker.
set -uo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/demo-lib.sh"

need docker; need_operator_port
step "0. Sign in"
open_session
ok "Satish is signed in through the edge" "Everyday $from"
c1=$((run % 90 + 10))   # cents that differ from run to run, so a repeat warning never gets in the way

# ----------------------------------------------------------------------------------------------------------------------
step "1 and 2. Pay a biller (#310)"
bill() { # key billerCode reference amountMinor -> sets $pid; $http and $body hold the answer
  api -H "Idempotency-Key: $1" -d "{\"type\":\"BILL\",\"fromAccountId\":\"$from\",\"amount\":$(money "$4"),\"billerCode\":\"$2\",\"billReference\":\"$3\",\"reference\":\"M3 demo\"}" \
    "$edge/v1/payments" >/dev/null
  pid="$(jq -r '.paymentId // empty' <<<"$body" 2>/dev/null)"
}
bill "m3-$run-b1" SINGTEL SG20261234 $((8000 + c1)); id="$pid"
if [[ -n "$id" ]]; then s="$(finish "$id")"; else s="{\"status\":\"no payment, http $http\"}"; fi
expect "a SINGTEL bill with a valid reference is paid" "$(brief "$s")" COMPLETED "${id:-none}"
bill "m3-$run-b2" OWN-CARD 5555555555554444 $((2000 + c1)); id="$pid"
if [[ -n "$id" ]]; then s="$(finish "$id")"; else s="{\"status\":\"no payment, http $http\"}"; fi
expect "the bank's own card is paid as a biller" "$(brief "$s")" COMPLETED "${id:-none}"

step "3. A wrong reference is refused before it is sent (#310)"
api -H 'Content-Type: application/json' -d '{"reference":"not-a-reference"}' "$edge/v1/payments/billers/SINGTEL:check-reference" >/dev/null
expect "check-reference refuses a wrong reference" "$http $(jq -r '.code // empty' <<<"$body")" "422 BILLER_REFERENCE_INVALID" "$(jq -r '.detail // .message // empty' <<<"$body")"
words="$(jq -r '(.detail // .message // "") | tostring' <<<"$body")"
jargon='regex|Exception|\^|\$|\[A-Z'
if [[ -n "$words" && ! "$words" =~ $jargon ]]; then ok "the refusal is in plain words" "$words"; else bad "the refusal is in plain words" "got '$words'"; fi
api -H 'Content-Type: application/json' -d '{"reference":"SG20261234"}' "$edge/v1/payments/billers/SINGTEL:check-reference" >/dev/null
expect "check-reference accepts a valid reference" "$http" 204
bill "m3-$run-b3" SINGTEL not-a-reference $((1000 + c1)); id="$pid"
if [[ -z "$id" ]]; then
  expect "a bill with a wrong reference is refused when it is placed" "$http" 422 "$(jq -r '.code // empty' <<<"$body")"
else
  s="$(waitfor "$id" 40 '.status == "REJECTED"')"
  expect "a bill with a wrong reference ends REJECTED, never PENDING" "$(brief "$s")" "REJECTED BILLER_REFERENCE_INVALID" "$id"
fi

# ----------------------------------------------------------------------------------------------------------------------
step "4. A future-dated payment waits (#311)"
sat="$(saturday_after 4)"
ida="$(pay_dbs "m3-$run-s1" $((1100 + c1)) ",\"requestedExecutionDate\":\"$sat\"")"
s="$(status "${ida:-x}")"
expect "a payment dated $sat (a Saturday) is SCHEDULED, not sent" "$(jq -r .status <<<"$s")" SCHEDULED "${ida:-none}"
# The orders for checks 5 and 6 are placed now, a business day ahead.
d10="$(weekday_in 10)"; d12="$(weekday_in 12)"
idb="$(pay_dbs "m3-$run-s2" 6000 ",\"requestedExecutionDate\":\"$d10\"")"
idc="$(pay_dbs "m3-$run-s3" $((500 + c1)) ",\"requestedExecutionDate\":\"$d12\"")"
api "$edge/v1/payments/scheduled?limit=100" >/dev/null
runs="$(jq -r --arg id "${ida:-x}" '[.data[]? | select(.paymentId == $id)][0].runsOn // empty' <<<"$body")"
if [[ -n "$runs" && "$runs" > "$sat" && "$(dow "$runs")" -lt 6 ]]; then ok "the Saturday date moved to the next business day" "requested $sat, runs on $runs"
else bad "the Saturday date moved to the next business day" "requested $sat, runs on '$runs' (http $http)"; fi

# ----------------------------------------------------------------------------------------------------------------------
step "5. On the day, every check runs again (#311)"
tokens
propose() { # perPayment minor -> changeId; one cap for every channel
  op "$maker" POST /api/v1/bank-limit-changes "{\"limitType\":\"SG_FAST\",\"dailyLimit\":$(money 100000000),\"perPaymentLimit\":$(money "$1"),\"reason\":\"M3 demo\"}" | jq -r '.changeId // empty'
}
approve() { # changeId -> http of the approval by the second person
  local et; et="$(etag "$checker" "/api/v1/bank-limit-changes/$1")"
  op "$checker" POST "/api/v1/bank-limit-changes/$1:approve" '' -H "If-Match: $et" >/dev/null; printf '%s' "$http"
}
restore_cap() { tokens >/dev/null 2>&1; local c; c="$(propose 50000000)"; [[ -n "$c" ]] && approve "$c" >/dev/null; }
demo_cleanup_hooks="restore_cap"
cap="$(propose 3000)"
if [[ -n "$cap" && "$(approve "$cap")" == 200 ]]; then ok "the SG_FAST cap is lowered to S\$30.00 by maker and checker" "$cap"; else bad "the SG_FAST cap is lowered to S\$30.00" "no approved change (http $http $body)"; fi
# The date moves to "today": the order's execution date is put one day back (the payments clock is the system clock).
pgq "update payments.pay_order set requested_execution_date = current_date - 1 where payment_id = '${idb:-x}' and status = 'SCHEDULED'" >/dev/null
say "      (demo only: the S\$60.00 order's execution date was moved to yesterday in the payments database)"
s="$(waitfor "${idb:-x}" 150 '.status == "REJECTED" or .status == "COMPLETED"')"
expect "the S\$60.00 order ran on its day and was refused by the lower cap" "$(brief "$s")" "REJECTED LIMIT_EXCEEDED" "${idb:-none}"
restore_cap; demo_cleanup_hooks=""
say "      (the cap was raised again so the stack is as it was found)"

step "6. The customer cancels a scheduled payment (#311)"
api -X POST -H "Idempotency-Key: m3-$run-c1" "$edge/v1/payments/${idc:-x}:cancel" >/dev/null
expect "cancel answers 204" "$http" 204 "${idc:-none}"
s="$(status "${idc:-x}")"
expect "the cancelled payment reads REJECTED SCHEDULE_CANCELLED" "$(brief "$s")" "REJECTED SCHEDULE_CANCELLED"

# ----------------------------------------------------------------------------------------------------------------------
step "7. A repeating plan (#312)"
first="$(weekday_in 20)"; amt=$((2500 + c1))
idr="$(pay_dbs "m3-$run-r1" "$amt" ",\"requestedExecutionDate\":\"$first\",\"recurrence\":{\"frequency\":\"MONTHLY\",\"interval\":1,\"count\":3}")"
s="$(status "${idr:-x}")"
expect "the first order of the plan is SCHEDULED" "$(jq -r .status <<<"$s")" SCHEDULED "${idr:-none} on $first"
plan=""
for _ in $(seq 1 30); do
  api "$edge/v1/payments/standing-instructions" >/dev/null
  plan="$(jq -c --argjson a "$amt" '[.data[]? | select(.amount.amountMinor == $a)][0] // empty' <<<"$body")"
  [[ -n "$plan" ]] && break; sleep 2
done
iid="$(jq -r '.instructionId // empty' <<<"$plan")"
expect "a standing instruction exists and is ACTIVE" "$(jq -r '.status // empty' <<<"$plan")" ACTIVE "$iid $(jq -c '{frequency, nextOccurrence, nextRun}' <<<"${plan:-null}" 2>/dev/null)"
n0="$(jq -r '.nextOccurrence // 0' <<<"$plan")"
api -H "Idempotency-Key: m3-$run-r2" -d '{}' "$edge/v1/payments/standing-instructions/${iid:-x}:skip" >/dev/null
expect "skip moves the plan to its next payment" "$http $(jq -r '.nextOccurrence // 0' <<<"$body")" "200 $((n0 + 1))"
api -H "Idempotency-Key: m3-$run-r3" -d "{\"amount\":$(money $((amt - 100)))}" "$edge/v1/payments/standing-instructions/${iid:-x}:change-amount" >/dev/null
expect "a lower amount is taken without step-up" "$http $(jq -r '.amount.amountMinor // 0' <<<"$body")" "200 $((amt - 100))"
api -H "Idempotency-Key: m3-$run-r4" -d '{}' "$edge/v1/payments/standing-instructions/${iid:-x}:stop" >/dev/null
expect "stop ends the plan" "$http $(jq -r '.status // empty' <<<"$body")" "200 STOPPED"

step "8. The lists"
api "$edge/v1/payments/billers" >/dev/null
expect "the biller list answers and holds SINGTEL and OWN-CARD" "$http $(jq -r '[.data[]?.billerCode] | (index("SINGTEL") != null and index("OWN-CARD") != null)' <<<"$body")" "200 true"
api "$edge/v1/payments/methods" >/dev/null
expect "the pay methods answer" "$http" 200
api "$edge/v1/payments/scheduled?limit=100" >/dev/null
expect "the scheduled list answers and holds the Saturday order" "$http $(jq -r --arg id "${ida:-x}" '[.data[]? | select(.paymentId == $id)] | length' <<<"$body")" "200 1"
api "$edge/v1/payments/standing-instructions" >/dev/null
expect "the standing instruction list answers" "$http" 200
s="$(status "${ida:-x}")"
expect "a scheduled payment can be read" "$(jq -r '.status // empty' <<<"$s")" SCHEDULED "${ida:-none}"

# ----------------------------------------------------------------------------------------------------------------------
step "9 to 11. Direct debit with eDDA (#313, #314)"
# Written from the acceptance criteria of #313 and #314. The route names below follow the hub's /hub/v1/mandates (simulator-control 1.4.0);
# when the BFF routes land, change them here if they differ. Until then the BFF answers 404 and the three checks are skipped.
skips=0
skip() { skips=$((skips + 1)); printf 'SKIP: %s\n      %s\n' "$1" "$2"; if [[ "${DEMO_STRICT:-0}" == 1 ]]; then bad "$1" "skipped under DEMO_STRICT=1: $2"; fi; }
api "$edge/v1/payments/mandates" >/dev/null
if [[ "$http" == 404 ]]; then
  for c in "9 eDDA request approved with step-up" "10 eDDA cancelled, a later debit refused" "11 a debit under a mandate alerts the customer"; do skip "$c" "the payments BFF has no /v1/payments/mandates yet (#313, #314)"; done
else
  hubacct="$from"; [[ "$hubacct" =~ ^[0-9]{3}- ]] || hubacct="100-200001-1"
  hub POST /hub/v1/simulator/mandate-requests "{\"customerId\":\"C-1001\",\"accountId\":\"$hubacct\",\"billerId\":\"B-INS-0042\",\"billerName\":\"Harbour Life Insurance\",\"billerReference\":\"POL-$run\",\"requestedLimit\":$(money 30000)}" >/dev/null
  mid="$(jq -r '.mandateId // empty' <<<"$body")"
  expect "the hub raised a mandate request" "$http" 201 "$mid"
  mine=""
  for _ in $(seq 1 20); do
    api "$edge/v1/payments/mandates" >/dev/null
    mine="$(jq -c '[.data[]? | select(.billerName == "Harbour Life Insurance" and .status == "PENDING_APPROVAL")][0] // empty' <<<"$body")"
    [[ -n "$mine" ]] && break; sleep 2
  done
  mref="$(jq -r '.mandateId // empty' <<<"$mine")"
  if [[ -n "$mref" ]]; then
    tok="$(stepup MANDATE_APPROVE "{\"mandateId\":\"$mref\"}")"
    api -H "Idempotency-Key: m3-$run-m1" -d "{\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/mandates/$mref:approve" >/dev/null
    expect "the customer approves the request with step-up and the mandate is ACTIVE" "$http $(jq -r '.status // empty' <<<"$body")" "200 ACTIVE" "$mref"
  else bad "the request reaches the customer" "no PENDING_APPROVAL mandate from Harbour Life Insurance in the list"; fi
  hub POST /hub/v1/simulator/debits "{\"mandateId\":\"$mid\",\"amount\":$(money 12000),\"debitId\":\"m3-$run-d1\"}" >/dev/null
  expect "a debit under the mandate is accepted by the hub" "$http $(jq -r .outcome <<<"$body")" "200 ACCEPTED"
  alerted=""
  for _ in $(seq 1 20); do
    api "$edge/v1/payments/alerts?limit=50" >/dev/null
    alerted="$(jq -r '[.data[]? | select((.kind // "") | test("DEBIT"))] | length' <<<"$body")"
    (( ${alerted:-0} >= 1 )) && break; sleep 2
  done
  expect "the debit alerts the customer" "$([[ ${alerted:-0} -ge 1 ]] && echo alerted || echo none)" alerted "alerts of kind DEBIT*: ${alerted:-0}"
  tok="$(stepup MANDATE_CANCEL "{\"mandateId\":\"${mref:-x}\"}")"
  api -H "Idempotency-Key: m3-$run-m2" -d "{\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/mandates/${mref:-x}:cancel" >/dev/null
  expect "the customer cancels the mandate" "$http $(jq -r '.status // empty' <<<"$body")" "200 CANCELLED" "${mref:-none}"
  hub POST /hub/v1/simulator/debits "{\"mandateId\":\"$mid\",\"amount\":$(money 12000),\"debitId\":\"m3-$run-d2\"}" >/dev/null
  expect "a later debit is refused" "$(jq -r '"\(.outcome) \(.reasonCode)"' <<<"$body")" "REFUSED NO_MANDATE"
fi
(( skips > 0 )) && say "      $skips check(s) skipped: eDDA is not built yet"
demo_finish
