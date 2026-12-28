#!/usr/bin/env bash
# Payments for a later day and every month, through the edge, as the customer app calls it.
#   1. A transfer to another account for a later working day waits and is listed under Upcoming.
#   2. A monthly plan to a new payee asks for its code once, and is listed under Upcoming.
#   3. Skip and stop work on a plan whose first payment still waits.
#   4. A new, lower amount is saved.
#   5. A plan that starts today sends its first payment today (today must be a working day).
set -uo pipefail
source "${HORUS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}/tools/demo-lib.sh"
today="$(sgd_date 0)"
(( $(dow "$today") < 6 )) || die "today ($today) is not a working day"
c1=$((run % 90 + 10)); once=$((1100 + c1)); plan_a=$((300000 + c1 * 100)); plan_b=$((3300 + c1)); plan_t=$((4400 + c1))
later="$(weekday_in 3)"; first="$(weekday_in 6)"
open_session
everyday_balance() { api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Everyday") | .balance.amountMinor'; }
plans() { api "$edge/v1/payments/standing-instructions"; }
plan_of() { plans | jq -c --argjson a "$1" '[.data[]? | select(.amount.amountMinor == $a)][0] // {}'; }
listed() { api "$edge/v1/payments/scheduled?limit=100" | jq -r --arg id "$1" '[.data[]? | select(.paymentId == $id)] | length'; }
new_payee() { # key minor date [recurrence json]
  api -H "Idempotency-Key: later-$run-$1" -d "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"$from\",\"amount\":$(money "$2"),\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},\"reference\":\"Later $1\",\"requestedExecutionDate\":\"$3\"${4:+,\"recurrence\":$4}}" "$edge/v1/payments" | jq -r '.paymentId // empty'
}
monthly='{"frequency":"MONTHLY","interval":1,"count":12}'
watch_code() { # paymentId seconds -> yes when the status was PENDING_AUTH at any read in that time, else no (reads only; a short wait proves nothing)
  local i r=no s
  for i in $(seq 1 "$2"); do
    s="$(status "$1")"; [[ "$(jq -r .status <<<"$s")" == PENDING_AUTH ]] && { r=yes; break; }; sleep 1
  done
  printf '%s' "$r"
}
asked_for() { # paymentId seconds -> yes when the bank asked for a code within that time (it is then signed once), else no
  local r; r="$(watch_code "$1" "$2")"
  if [[ "$r" == yes ]]; then sign "$1"; fi
  waitfor "$1" 60 '.status == "PENDING" and .scheduledFor != null' >/dev/null
  printf '%s' "$r"
}
amount_text() { printf '%s.%02d' "$(( $1 / 100 ))" "$(( $1 % 100 ))"; }

step "1. A transfer for $later"
ida="$(new_payee once "$once" "$later")"
asked="$(asked_for "${ida:-x}" 20)"
s="$(waitfor "${ida:-x}" 60 '.status == "PENDING" and .scheduledFor != null')"
expect "the payment waits for its day" "$(jq -r '"\(.status) \(.scheduledFor)"' <<<"$s")" "PENDING $later" "${ida:-none} (code asked: $asked)"
expect "it is listed under Upcoming" "$(listed "${ida:-x}")" 1

step "2. A monthly plan of 12 payments from $first, S\$$(amount_text "$plan_a") a month, to a new payee"
b0="$(everyday_balance)"
idb="$(new_payee plan "$plan_a" "$first" "$monthly")"
# The payment is PENDING for a moment while the bank still decides, so only PENDING_AUTH counts as "asked"; waitfor fails when it never comes.
s="$(waitfor "${idb:-x}" 60 '.status == "PENDING_AUTH"')"
expect "the bank asks for the code at set-up" "$(jq -r .status <<<"$s")" PENDING_AUTH "${idb:-none}"
expect "no money moved before the code" "$(( b0 - $(everyday_balance) ))" 0 "balance before $b0"
say "      INFO (#775, known, not checked here): label of the plan before the code: $(plan_of "$plan_a" | jq -r '.status // "none"')"
sign "$idb"
expect "the signing call is answered 2xx" "$([[ "$http" == 2?? ]] && echo yes || echo no)" yes "http $http"
waitfor "$idb" 60 '.status == "PENDING" and .scheduledFor != null' >/dev/null
again="$(watch_code "${idb:-x}" 30)"
s="$(status "$idb")"
expect "after the code the payment waits and the code is not asked again within 30 s" "$again $(jq -r '.status' <<<"$s")" "no PENDING" "$(jq -c '{status,scheduledFor}' <<<"$s")"
p="$(plan_of "$plan_a")"; id_a="$(jq -r '.instructionId // empty' <<<"$p")"
expect "the plan is listed under Upcoming, its first payment next" "$(jq -r '"\(.status) \(.nextOccurrence) \(.nextRun)"' <<<"$p")" "ACTIVE 1 $first" "$id_a"

step "3. Skip, then stop"
api -X POST -H "Idempotency-Key: later-$run-skip" -d '{"occurrence":1}' "$edge/v1/payments/standing-instructions/$id_a:skip" >/dev/null
expect "skip answers" "$http" 200
p="$(plan_of "$plan_a")"
expect "after the skip the plan is on its second payment" "$(jq -r '"\(.status) \(.nextOccurrence)"' <<<"$p")" "ACTIVE 2" "$(jq -c '{nextRun,skipped}' <<<"$p")"
api -X POST -H "Idempotency-Key: later-$run-stop" "$edge/v1/payments/standing-instructions/$id_a:stop" >/dev/null
expect "stop answers" "$http" 200
p="$(plan_of "$plan_a")"
expect "the plan is no longer active" "$([[ "$(jq -r '.status' <<<"$p")" != ACTIVE ]] && echo stopped || echo active)" stopped "$(jq -r .status <<<"$p")"

step "4. A new amount is saved"
idc="$(new_payee change "$plan_b" "$first" "$monthly")"
# What this head is meant to do: the pay-step-up rules ask for a code on a payee that is saved and new (SU-NEW-PAYEE-FLAG, SU-NEW-PAYEE-AGE)
# or from S$1,000 for this payment type. The launcher fills payeeNew only when the order names a saved payee (payeeId) and payeeAgeHours is a
# fixed 100000, and this order names none (the order is then NOT_APPLICABLE: the amount floors and the rule set decide). So a small plan to an
# unsaved payee is NOT meant to be asked for a code; if the bank asks, or if payments refuses it, the line stays red as a finding.
asked_small="$(asked_for "${idc:-x}" 40)"
say "      INFO: code asked for the small plan within 40 s: $asked_small"
expect "a small plan (S\$$(amount_text "$plan_b")) to an unsaved payee is not asked for a code" "$asked_small" no "${idc:-none}"
p="$(plan_of "$plan_b")"; id_b="$(jq -r '.instructionId // empty' <<<"$p")"
lower=$((plan_b - 100))
api -X POST -H "Idempotency-Key: later-$run-amount" -d "{\"amount\":$(money "$lower")}" "$edge/v1/payments/standing-instructions/$id_b:change-amount" >/dev/null
expect "the change answers" "$http" 200
expect "the new amount is read back" "$(plans | jq -r --arg i "$id_b" '[.data[] | select(.instructionId == $i)][0].amount.amountMinor')" "$lower"
api -X POST -H "Idempotency-Key: later-$run-stop-b" "$edge/v1/payments/standing-instructions/$id_b:stop" >/dev/null

step "5. A plan that starts today ($today)"
b0="$(everyday_balance)"
idt="$(api -H "Idempotency-Key: later-$run-today" -d "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"$from\",\"payeeId\":\"pye_01JD0000000000000000000001\",\"amount\":$(money "$plan_t"),\"creditorAccount\":{\"accountNumber\":\"100-300001-5\",\"bankCode\":\"HORUSSGSG\",\"name\":\"Rohan Nair\"},\"reference\":\"Later today\",\"requestedExecutionDate\":\"$today\",\"recurrence\":{\"frequency\":\"MONTHLY\",\"interval\":1,\"count\":2}}" "$edge/v1/payments" | jq -r '.paymentId // empty')"
s="$(finish "${idt:-x}")"
expect "the first payment is sent today" "$(brief "$s")" COMPLETED "${idt:-none}"
sleep 5
expect "the balance went down by that payment" "$(( b0 - $(everyday_balance) ))" "$plan_t"
p="$(plan_of "$plan_t")"; id_t="$(jq -r '.instructionId // empty' <<<"$p")"
expect "the plan waits for its second payment" "$(jq -r '"\(.status) \(.nextOccurrence)"' <<<"$p")" "ACTIVE 2" "$id_t"
api -X POST -H "Idempotency-Key: later-$run-stop-t" "$edge/v1/payments/standing-instructions/$id_t:stop" >/dev/null
api -X POST -H "Idempotency-Key: later-$run-cancel" "$edge/v1/payments/${ida:-x}:cancel" >/dev/null

demo_finish
