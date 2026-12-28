#!/usr/bin/env bash
# Milestone 3 of the payments goal (#317): bills, scheduled and repeating payments, and direct debits (eDDA), shown through the real edge
# and the payments BFF (the customer side) and the payments operator API (the bank side). One PASS or FAIL line per check.
#
#   1  pay a utility bill (SINGTEL) with a valid reference                       (#310)
#   2  pay the bank's own card (OWN-CARD) as a biller                             (#310)
#   3  a wrong reference is refused before it is sent, in plain words             (#310)
#   4  a payment dated on a Saturday waits (PENDING with scheduledFor) and is moved to a business day (#311)
#   5  on its day every check runs again: a payment is refused because the cap was lowered in between (#311)
#   6  the customer cancels a scheduled payment                                   (#311)
#   7  a repeating plan makes a standing instruction and a first order; skip, lower the amount, stop (#312)
#      and the second payment of a daily plan is sent on its day by itself, once, with nobody signed in       (#732)
#      and a payment of more than S$1,000.00 for a later date asks for the code when it is made, not on its day  (#740)
#   8  the lists: billers, pay methods, scheduled payments, standing instructions
#   9  an eDDA request arrives from a biller and the customer approves it with step-up    (#313)
#  10  the customer cancels the eDDA and the next debit is refused                       (#314)
#  11  a debit under a mandate arrives as an advice, shows under the direct debit and alerts the customer, and the alert reaches the notification adapter (#313)
# The customer contract (payments BFF) has no SCHEDULED status: a payment that waits for its day reads PENDING with scheduledFor set.
# The payments service itself holds the order as SCHEDULED; the script asserts the BFF contract only.
# Checks 9 to 11 use the direct-debit routes of the payments BFF (/v1/payments/direct-debits) and the hub's simulator control API.
#
# Timing. The payments service runs on the system clock, not on the hub's simulator clock, so "the day arrives" is shown by moving the
# order's execution date to yesterday in the payments database (demo only); the activation job (every 30 seconds) then runs the order.
# For the later payment of a plan nothing in the database is changed: the payments service alone is started in a time zone where it is still
# yesterday, the plan is made there, and the service is started again in the bank's zone. The zone is worked out from the hour, so this also
# runs between midnight and 03:00 Singapore time.
# The cap is lowered and raised again by two operators (maker-checker), so the stack is left as it was found.
#
# Expected today: this script encodes the behaviour the issues ask for. It fails on a stack built from a main that still has the service
# scope, bill screening and the recall fixes missing, and passes once they are merged.
#
# Needs `make demo-up` running (edge 8080, payments 8082 on 127.0.0.1, hub 8092, Keycloak 8180), curl, jq, openssl, python3, docker.
set -uo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/demo-lib.sh"

# What the BFF contract says of a payment that waits for its day: PENDING, with scheduledFor set.
# It says so a moment after the payment is made, once it is known that nothing is left to confirm (#740).
settled_to_wait() { waitfor "$1" 60 '.scheduledFor != null or .status != "PENDING"'; } # paymentId -> status
waiting() { jq -r '"\(.status) \(if .scheduledFor then "scheduledFor" else "no-scheduledFor" end)"' <<<"$1"; }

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
# The payee is not saved, so the customer confirms the payment with the code when it is made; it then waits for its day.
book() { # key amountMinor date [extra json fields, starting with a comma] -> paymentId
  local id; id="$(pay_dbs "$1" "$2" ",\"requestedExecutionDate\":\"$3\"${4:-}")"
  [[ -n "$id" ]] || return 0
  waitfor "$id" 15 '.status == "PENDING_AUTH"' >/dev/null && sign "$id" >/dev/null
  waitfor "$id" 30 '.status == "PENDING" and .scheduledFor != null' >/dev/null
  printf '%s' "$id"
}
sat="$(saturday_after 4)"
ida="$(book "m3-$run-s1" $((1100 + c1)) "$sat")"
s="$(settled_to_wait "${ida:-x}")"
expect "a payment dated $sat (a Saturday) waits (PENDING with scheduledFor), not sent" "$(waiting "$s")" "PENDING scheduledFor" "${ida:-none} $(jq -c '{status, scheduledFor}' <<<"$s" 2>/dev/null)"
# The orders for checks 5 and 6 are placed now, a business day ahead.
d10="$(weekday_in 10)"; d12="$(weekday_in 12)"
idb="$(book "m3-$run-s2" 6000 "$d10")"
idc="$(book "m3-$run-s3" $((500 + c1)) "$d12")"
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
pgq "update payments.pay_order set requested_execution_date = (now() at time zone 'Asia/Singapore')::date - 1 where payment_id = '${idb:-x}' and status = 'SCHEDULED'" >/dev/null
say "      (demo only: the S\$60.00 order's execution date was moved to yesterday in the payments database)"
s="$(waitfor "${idb:-x}" 150 '.status == "REJECTED" or .status == "COMPLETED"')"
expect "the S\$60.00 order ran on its day and was refused by the lower cap" "$(brief "$s")" "REJECTED PER_PAYMENT_LIMIT_EXCEEDED" "${idb:-none}"
restore_cap; demo_cleanup_hooks=""
say "      (the cap was raised again so the stack is as it was found)"

step "6. The customer cancels a scheduled payment (#311)"
api -X POST -H "Idempotency-Key: m3-$run-c1" "$edge/v1/payments/${idc:-x}:cancel" >/dev/null
expect "cancel answers 204" "$http" 204 "${idc:-none}"
# The case closes a moment after the cancel is accepted: poll until it reaches the end state.
s="$(waitfor "${idc:-x}" 60 '.status == "REJECTED"')"
expect "the cancelled payment reads REJECTED SCHEDULE_CANCELLED" "$(brief "$s")" "REJECTED SCHEDULE_CANCELLED" "${idc:-none}"

# ----------------------------------------------------------------------------------------------------------------------
step "7. A repeating plan (#312)"
first="$(weekday_in 20)"; amt=$((2500 + c1))
idr="$(book "m3-$run-r1" "$amt" "$first" ",\"recurrence\":{\"frequency\":\"MONTHLY\",\"interval\":1,\"count\":3}")"
s="$(settled_to_wait "${idr:-x}")"
expect "the first order of the plan waits (PENDING with scheduledFor)" "$(waiting "$s")" "PENDING scheduledFor" "${idr:-none} on $first"
plan=""
for _ in $(seq 1 30); do
  api "$edge/v1/payments/standing-instructions" >/dev/null
  plan="$(jq -c --argjson a "$amt" '[.data[]? | select(.amount.amountMinor == $a)][0] // empty' <<<"$body")"
  [[ -n "$plan" ]] && break; sleep 2
done
iid="$(jq -r '.instructionId // empty' <<<"$plan")"
expect "the plan is ACTIVE and its first payment is the next one" "$(jq -r '"\(.status) \(.nextOccurrence)"' <<<"${plan:-null}")" "ACTIVE 1" "$iid $(jq -c '{frequency, nextOccurrence, nextRun}' <<<"${plan:-null}" 2>/dev/null)"
api -H "Idempotency-Key: m3-$run-r2" -d '{"occurrence":1}' "$edge/v1/payments/standing-instructions/${iid:-x}:skip" >/dev/null
s="$(waitfor "${idr:-x}" 60 '.status == "REJECTED"')"
expect "skip cancels the first payment and the second is next" "$http $(jq -r '"\(.cancelledOccurrence) \(.nextOccurrence)"' <<<"$body") $(brief "$s")" "200 1 2 REJECTED SCHEDULE_CANCELLED"
api -H "Idempotency-Key: m3-$run-r3" -d "{\"amount\":$(money $((amt - 100)))}" "$edge/v1/payments/standing-instructions/${iid:-x}:change-amount" >/dev/null
expect "a lower amount is taken without step-up" "$http $(jq -r '.amount.amountMinor // 0' <<<"$body")" "200 $((amt - 100))"
api -H "Idempotency-Key: m3-$run-r4" -d '{}' "$edge/v1/payments/standing-instructions/${iid:-x}:stop" >/dev/null
expect "stop ends the plan" "$http $(jq -r '.status // empty' <<<"$body")" "200 STOPPED"

# ---- a later payment really goes out (#732)
compose_up() { docker compose -f "$demo_root/deploy/compose.yml" -f "$demo_root/deploy/compose.operator-port.yml" "$@"; }
weekday_name() { case $(( ($(dow "$1") + $2 - 1) % 7 )) in 0) echo MONDAY;; 1) echo TUESDAY;; 2) echo WEDNESDAY;; 3) echo THURSDAY;; 4) echo FRIDAY;; 5) echo SATURDAY;; 6) echo SUNDAY;; esac; }
payments_in_zone() { # zone: only the payments service starts again; the two days off are moved away from the two days used here
  printf 'services:\n  payments:\n    environment:\n      PAYMENTS_BUSINESS_ZONE: "%s"\n      PAYMENTS_SCHEDULING_WEEKEND: "%s"\n      PAYMENTS_SCHEDULING_HOLIDAYS: "2020-01-01"\n' \
    "$1" "$(weekday_name "$day2" 2),$(weekday_name "$day2" 3)" >"$work/zone.yml"
  compose_up -f "$work/zone.yml" up -d --no-deps --no-build --wait --wait-timeout 180 payments >"$work/zone.log" 2>&1 || { cat "$work/zone.log"; return 1; }
}
payments_as_found() { compose_up up -d --no-deps --no-build --wait --wait-timeout 180 payments; }
day2="$(sgd_date 0)"
day1="$(TZ=Asia/Singapore date -v-1d +%F 2>/dev/null || TZ=Asia/Singapore date -d '-1 day' +%F)"
back=$(( 10#$(TZ=Asia/Singapore date +%H) + 4 )); (( back > 18 )) && back=18   # hours behind UTC that make it yesterday, whatever the hour
demo_cleanup_hooks="payments_as_found"
payments_in_zone "$(printf -- '-%02d:00' "$back")"
expect "payments is started where it is still $day1" "$?" 0 "zone -$back:00"
amt2=$((3700 + c1))
idd="$(pay_dbs "m3-$run-r5" "$amt2" ",\"requestedExecutionDate\":\"$day1\",\"recurrence\":{\"frequency\":\"DAILY\",\"interval\":1,\"count\":2}")"
s="$(finish "${idd:-x}")"
expect "the first payment of a daily plan is sent" "$(brief "$s")" COMPLETED "${idd:-none}"
api "$edge/v1/payments/standing-instructions" >/dev/null
plan2="$(jq -r --argjson a "$amt2" '[.data[]? | select(.amount.amountMinor == $a)][0].instructionId // empty' <<<"$body")"
# One dollar less, so the repeat warning (same payee and amount inside ten minutes) has nothing to say about a plan that runs a day in a minute.
api -H "Idempotency-Key: m3-$run-r6" -d "{\"amount\":$(money $((amt2 - 100)))}" "$edge/v1/payments/standing-instructions/${plan2:-x}:change-amount" >/dev/null
expect "the second payment is for $day2 and waits" "$http $(jq -r '"\(.nextOccurrence) \(.nextRun)"' <<<"$body")" "200 2 $day2" "${plan2:-none}"
# From S$1,000.00 a payment needs a code. For a later date it is asked for now, once, and not on the day, when nobody is there (#740).
ide="$(pay_dbs "m3-$run-s4" $((100000 + c1)) ",\"requestedExecutionDate\":\"$day2\"")"
s="$(settled_to_wait "${ide:-x}")"
expect "a large payment for $day2 asks for the code when it is made" "$(brief "$s")" PENDING_AUTH "${ide:-none}"
sign "${ide:-x}"
s="$(waitfor "${ide:-x}" 60 '.scheduledFor != null and .status != "PENDING_AUTH"')"
expect "confirmed, it waits for its day" "$(waiting "$s")" "PENDING scheduledFor" "${ide:-none}"
# The two days stay working days until the payment is sent, so this also runs on a weekend or a holiday.
payments_in_zone "Asia/Singapore"; expect "payments is started again in the bank's zone" "$?" 0 "its day is $day2"
order2() { [[ "$plan2" =~ ^sti_[0-9A-Z]+$ ]] && pgq "select payment_id from payments.pay_standing_instruction_order where instruction_id = '$plan2' and occurrence = 2"; }
second=""
for _ in $(seq 1 60); do second="$(order2)"; [[ "$second" == pmt_* ]] && break; second=""; sleep 3; done
s="$(waitfor "${second:-x}" 60 '.status == "COMPLETED" or .status == "REJECTED"')"
expect "the second payment of the plan was sent by itself, for the plan's new amount" "$(brief "$s") $(jq -r '.amount.amountMinor // 0' <<<"$s")" "COMPLETED $((amt2 - 100))" "${second:-none}"
api "$edge/v1/payments/standing-instructions" >/dev/null
expect "the plan is complete and made two payments, no more" "$(jq -r --arg i "${plan2:-x}" '[.data[]? | select(.instructionId == $i)][0].status // "none"' <<<"$body") $(pgq "select count(*) from payments.pay_standing_instruction_order where instruction_id = '${plan2:-x}'")" "COMPLETED 2" "${plan2:-none}"
s="$(waitfor "${ide:-x}" 150 '.status != "PENDING"')"
expect "the large payment was sent on its day and no code was asked for again" "$(brief "$s")" COMPLETED "${ide:-none}"
payments_as_found >/dev/null 2>&1; demo_cleanup_hooks=""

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
expect "a scheduled payment can be read (PENDING with scheduledFor)" "$(waiting "$s")" "PENDING scheduledFor" "${ida:-none}"

# ----------------------------------------------------------------------------------------------------------------------
step "9 to 11. Direct debit with eDDA (#313, #314)"
# Harbour Life Insurance asks Satish for a GIRO direct debit of at most SGD 300 a collection. He approves it with a step-up,
# the hub collects SGD 120 once, he cancels with a step-up, and a later collection is refused.
hubacct="$from"; [[ "$hubacct" =~ ^[0-9]{3}- ]] || hubacct="100-200001-1"
hub POST /hub/v1/simulator/mandate-requests "{\"customerId\":\"C-1001\",\"accountId\":\"$hubacct\",\"billerId\":\"B-INS-0042\",\"billerName\":\"Harbour Life Insurance\",\"billerReference\":\"POL-$run\",\"requestedLimit\":$(money 30000)}" >/dev/null
mid="$(jq -r '.mandateId // empty' <<<"$body")"
expect "the hub raised a mandate request" "$http" 201 "$mid"
mine=""
for _ in $(seq 1 20); do
  api "$edge/v1/payments/direct-debits" >/dev/null
  mine="$(jq -c --arg id "$mid" '[.directDebits[]? | select(.mandateId == $id and .status == "PENDING_APPROVAL")][0] // empty' <<<"$body")"
  [[ -n "$mine" ]] && break; sleep 2
done
mref="$(jq -r '.mandateId // empty' <<<"$mine")"
expect "the request reaches the customer as PENDING_APPROVAL" "${mref:+waiting}" waiting "${mref:-none}"
tok="$(stepup MANDATE_APPROVE "{\"mandateId\":\"${mref:-x}\",\"currency\":\"SGD\",\"amountMinor\":\"30000\"}")"
api -H "Idempotency-Key: m3-$run-m1" -d "{\"perDebitLimit\":$(money 30000),\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/direct-debits/${mref:-x}:approve" >/dev/null
expect "the customer approves the request with step-up and the mandate is ACTIVE" "$http $(jq -r '.status // empty' <<<"$body")" "200 ACTIVE" "${mref:-none}"
hub POST /hub/v1/simulator/debits "{\"mandateId\":\"$mid\",\"amount\":$(money 12000),\"debitId\":\"m3-$run-d1\"}" >/dev/null
expect "a debit under the mandate is accepted by the hub" "$http $(jq -r .outcome <<<"$body")" "200 ACCEPTED"
seen=""
for _ in $(seq 1 20); do
  api "$edge/v1/payments/direct-debits/${mref:-x}" >/dev/null
  seen="$(jq -r --arg d "m3-$run-d1" '[.recentDebits[]? | select(.debitId == $d)] | length' <<<"$body")"
  (( ${seen:-0} >= 1 )) && break; sleep 2
done
# The alert is stored and published as payments.alert.raised.v1, which the payments BFF pushes (D-051). Like the recall alert it is kept
# off GET /v1/payments/alerts, so the check reads the stored alert and the pushed event in the payments database (demo only).
alerted=""
for _ in $(seq 1 20); do
  alerted="$(pgq "select count(*) from payments.pay_alert a join payments.pay_outbox o on o.event_type = 'payments.alert.raised.v1' and o.payload->'data'->>'alertId' = a.alert_id where a.kind = 'MANDATE_DEBIT' and a.party_id = 'C-1001' and a.source_key = 'm3-$run-d1' and o.payload->'data'->>'kind' = 'MANDATE_DEBIT'" | tr -d '[:space:]')"
  [[ "${alerted:-0}" =~ ^[0-9]+$ ]] && (( alerted >= 1 )) && break; sleep 2
done
expect "the debit shows under the direct debit and alerts the customer" "$([[ ${seen:-0} -ge 1 ]] && echo shown || echo none) $([[ ${alerted:-0} -ge 1 ]] && echo alerted || echo none)" "shown alerted" "debits seen: ${seen:-0}, MANDATE_DEBIT alerts: ${alerted:-0}"
# payment-process turns that alert into a notification (payment-process.alert-notify): it reaches the notification adapter, template MANDATE_DEBIT.
notified=""
for _ in $(seq 1 20); do
  notified="$(notifyq C-1001 | jq -r '[.items[]? | select(.template == "MANDATE_DEBIT" and .event == "MANDATE_DEBIT")] | length' 2>/dev/null)"
  [[ "${notified:-0}" =~ ^[0-9]+$ ]] && (( notified >= 1 )) && break; sleep 2
done
expect_re "the debit alert reaches the notification adapter" "${notified:-0}" '^[1-9][0-9]*$' "MANDATE_DEBIT notifications for C-1001: ${notified:-0}"
tok="$(stepup MANDATE_CANCEL "{\"mandateId\":\"${mref:-x}\"}")"
api -H "Idempotency-Key: m3-$run-m2" -d "{\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/direct-debits/${mref:-x}:cancel" >/dev/null
expect "the customer cancels the mandate" "$http $(jq -r '.status // empty' <<<"$body")" "200 CANCELLED" "${mref:-none}"
hub POST /hub/v1/simulator/debits "{\"mandateId\":\"$mid\",\"amount\":$(money 12000),\"debitId\":\"m3-$run-d2\"}" >/dev/null
expect "a later debit is refused" "$(jq -r '"\(.outcome) \(.reasonCode)"' <<<"$body")" "REFUSED NO_MANDATE"
demo_finish
