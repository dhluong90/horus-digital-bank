#!/usr/bin/env bash
# AT-14: payments that start by themselves because their day has come. Each is sent, and booked once.
#   1. A payment for a later day to a saved payee.
#   2. A plan that repeats every day: the first payment is sent when it is made, the second on its day, the third not yet.
#   3. A payment for a later day to a new payee. The customer confirms when making it and is not asked on the day (D-122).
#   4. The daily limit starts again with the new day: what was sent yesterday does not count today.
#
# How the day moves. The payments service takes its business day from its own setting PAYMENTS_BUSINESS_ZONE. The script starts that one
# service in a zone 18 hours behind UTC, where it is still yesterday, and makes the payments for "tomorrow", which is today in Singapore.
# Then it starts the service again in the bank's zone. No row and no date in the database is changed; the database is only read.
# The working days are set for the test (today and yesterday are working days), so it runs on any day of the week.
#
# A payment to a known payee (1, 2) asks for no code. A new payee (3) is confirmed once, when the payment is made (#762).
#
# Not between midnight and 03:00 Singapore time. Needs a clean stack from `make demo-up`, curl, jq, docker. Takes about 9 minutes.
set -uo pipefail
source "${HORUS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}/tools/demo-lib.sh"
need docker; need_operator_port
core="${CORE_ACL_URL:-http://localhost:8091}"
everyday=100-200001-1; rohan=100-300001-5
(( 10#$(TZ=Asia/Singapore date +%H) >= 3 )) || die "not between midnight and 03:00 Singapore time"
today="$(sgd_date 0)"; tomorrow="$(sgd_date 1)"
yesterday="$(TZ=Asia/Singapore date -v-1d +%F 2>/dev/null || TZ=Asia/Singapore date -d '-1 day' +%F)"
day_name() { case $(( ($(dow "$today") + $1 - 1) % 7 )) in 0) echo MONDAY;; 1) echo TUESDAY;; 2) echo WEDNESDAY;; 3) echo THURSDAY;; 4) echo FRIDAY;; 5) echo SATURDAY;; 6) echo SUNDAY;; esac; }
free_days="$(day_name 2),$(day_name 3)"   # the two days off of the test week, away from the days used here

compose() { docker compose -f "$demo_root/deploy/compose.yml" -f "$demo_root/deploy/compose.operator-port.yml" "$@"; }
in_zone() { # ZONE: only the payments service starts again
  printf 'services:\n  payments:\n    environment:\n      PAYMENTS_BUSINESS_ZONE: "%s"\n      PAYMENTS_SCHEDULING_WEEKEND: "%s"\n      PAYMENTS_SCHEDULING_HOLIDAYS: "2020-01-01"\n' "$1" "$free_days" >"$work/day.yml"
  compose -f "$work/day.yml" up -d --no-deps --no-build --wait --wait-timeout 180 payments >"$work/up.log" 2>&1 || { cat "$work/up.log"; return 1; }
  compose exec -T payments env | grep -qxF "PAYMENTS_BUSINESS_ZONE=$1"
}
as_found() { compose up -d --no-deps --no-build --wait --wait-timeout 180 payments; }
demo_cleanup_hooks="as_found"

place() { # KEY MINOR saved|new DATE [more fields, starting with a comma] -> paymentId
  local to
  if [[ "$3" == saved ]]; then to="\"payeeId\":\"pye_01JD0000000000000000000001\",\"creditorAccount\":{\"accountNumber\":\"$rohan\",\"bankCode\":\"HORUSSGSG\",\"name\":\"Rohan Nair\"}"
  else to='"creditorAccount":{"accountNumber":"0123456789","bankCode":"DBSSSGSG","name":"Lim Mei Ling"}'; fi
  api -H "Idempotency-Key: day-$run-$1" -d "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"$from\",\"amount\":$(money "$2"),$to,\"reference\":\"Day $1\",\"requestedExecutionDate\":\"$4\"${5:-}}" \
    "$edge/v1/payments" | jq -r '.paymentId // empty'
}
core_get() { curl -sS -H "Authorization: Bearer $(hubtoken)" "$core/core/v1/accounts/$1"; }
legs() { # ACCOUNT DIRECTION MINOR -> how many entries, and how many different references; "unread" when the core does not answer
  local e; e="$(core_get "$1/entries?limit=100")"
  jq -e '.data | type == "array"' >/dev/null 2>&1 <<<"$e" || { echo unread; return; }
  jq -r --arg d "$2" --argjson a "$3" '[.data[] | select(.direction == $d and .amount.amountMinor == $a)] | "\(length) \([.[].reference] | unique | length)"' <<<"$e"
}
wait_legs() { # MINOR WANTED seconds
  local i got; for i in $(seq 1 $(($3 / 5))); do got="$(legs "$everyday" DEBIT "$1")"; [[ "$got" == "$2" ]] && break; sleep 5; done; printf '%s' "$got"
}
balance() { core_get "$1" | jq -r '.balance.amountMinor'; }
used() { # what counts towards today's limit for bank transfers; "unread" when there is no answer
  api "$edge/v1/payments/limits" | jq -r '[.limits[]? | select(.limitType == "SG_FAST")][0] | if . == null then "unread" else (.used.amountMinor // 0) end' 2>/dev/null
}
plan() { api "$edge/v1/payments/standing-instructions" | jq -c --argjson a "$repeat" '[.data[]? | select(.amount.amountMinor == $a)][0] // {}'; }

open_session
c1=$((run % 90 + 10)); once=$((3100 + c1)); repeat=$((4200 + c1)); new=$((5300 + c1))
b0="$(balance "$everyday")"
seeded="$(used)"   # the demo data has bank transfers of today
expect_re "4. the limit of today can be read" "$seeded" '^[0-9]+$'
expect "nothing of these amounts is booked yet" "$(legs "$everyday" DEBIT "$once"), $(legs "$everyday" DEBIT "$repeat"), $(legs "$everyday" DEBIT "$new")" "0 0, 0 0, 0 0" "balance $b0"

# The demo data also has a bank transfer of the day before. It is read from the stored orders, not from the answer that is checked.
before="$(pgq "select coalesce(sum(amount_minor), 0) from payments.pay_order where payment_id like 'pmt_01JD%SEED%' and debtor_account_id = '$everyday' and payment_type like 'SG_FAST%' and business_date = '$yesterday'")"
expect_re "4. the demo data's transfers of $yesterday can be read" "$before" '^[0-9]+$'
[[ "$before" =~ ^[0-9]+$ ]] || before=0

step "The bank's day is $yesterday"
in_zone "-18:00"; expect "payments runs on the day before" "$?" 0 "PAYMENTS_BUSINESS_ZONE=-18:00, days off $free_days"
u0="$(used)"; expect "4. on the day before, the transfers of $today do not count" "$u0" "$before" "used today: $u0, on $today: $seeded"
ida="$(place once "$once" saved "$today")"
s="$(waitfor "${ida:-x}" 60 '.scheduledFor != null or .status != "PENDING"')"
expect "1. the payment to a saved payee waits for its day" "$(jq -r '"\(.status) \(.scheduledFor)"' <<<"$s")" "PENDING $today" "${ida:-none}"
idb="$(place repeat "$repeat" saved "$yesterday" ',"recurrence":{"frequency":"DAILY","interval":1,"count":3}')"
s="$(waitfor "${idb:-x}" 90 '.status == "COMPLETED" or .status == "REJECTED" or .status == "PENDING_AUTH"')"
expect "2. the first payment of the plan is sent at once" "$(brief "$s")" COMPLETED "${idb:-none}"
expect "2. the first payment is booked once" "$(wait_legs "$repeat" "1 1" 30)" "1 1" "debits of $repeat, different references"
expect "4. the first payment of the plan counts on its own day" "$(used)" "$((before + repeat))" "$before of the demo data, $repeat of the plan"
p="$(plan)"; plan_id="$(jq -r '.instructionId // empty' <<<"$p")"
expect "2. the second payment of the plan is for $today" "$(jq -r '"\(.status) \(.nextOccurrence) \(.nextRun)"' <<<"$p")" "ACTIVE 2 $today" "$plan_id"
idc="$(place new "$new" new "$today")"
s="$(waitfor "${idc:-x}" 60 '.scheduledFor != null or .status != "PENDING"')"
asked=no; if [[ "$(jq -r .status <<<"$s")" == PENDING_AUTH ]]; then asked=yes; sign "$idc"; s="$(waitfor "$idc" 60 '.scheduledFor != null and .status == "PENDING"')"; fi
expect "3. the payment to a new payee waits for its day" "$(jq -r '"\(.status) \(.scheduledFor)"' <<<"$s")" "PENDING $today" "${idc:-none}"
expect "3. the customer confirms a new payee when making the payment" "$asked" yes "D-122"
sleep 70   # two runs of the job that starts payments, still on the day before
expect "nothing is sent before its day" "$(legs "$everyday" DEBIT "$once"), $(legs "$everyday" DEBIT "$repeat"), $(legs "$everyday" DEBIT "$new")" "0 0, 1 1, 0 0"

step "The bank's day is $today"
in_zone "Asia/Singapore"; expect "payments runs on the bank's own day again" "$?" 0 "PAYMENTS_BUSINESS_ZONE=Asia/Singapore"
s="$(waitfor "${ida:-x}" 180 '.status == "COMPLETED" or .status == "REJECTED" or .status == "PENDING_AUTH"')"
expect "1. the payment to a saved payee is sent on its day" "$(brief "$s")" COMPLETED "${ida:-none}"
expect "2. the second payment of the plan is sent on its day" "$(wait_legs "$repeat" "2 2" 180)" "2 2" "debits of $repeat, different references"
s="$(waitfor "${idc:-x}" 60 '.status == "COMPLETED" or .status == "REJECTED" or .status == "PENDING_AUTH"')"
expect "3. the payment to a new payee is sent on its day, and the customer is not asked" "$(brief "$s")" COMPLETED "${idc:-none}"

step "Once each, also after every job has run again"
sleep 200   # a start that was lost is tried again after 2 to 3 minutes
expect "1. one debit, one credit at the payee's account" "$(legs "$everyday" DEBIT "$once"), $(legs "$rohan" CREDIT "$once")" "1 1, 1 1"
expect "2. one debit and one credit for each of two payments, the third is not sent" "$(legs "$everyday" DEBIT "$repeat"), $(legs "$rohan" CREDIT "$repeat")" "2 2, 2 2"
p="$(plan)"; expect "2. the third payment of the plan waits for $tomorrow" "$(jq -r '"\(.status) \(.nextOccurrence) \(.nextRun)"' <<<"$p")" "ACTIVE 3 $tomorrow"
read -r n1 _ <<<"$(legs "$everyday" DEBIT "$once")"; read -r n2 _ <<<"$(legs "$everyday" DEBIT "$repeat")"; read -r n3 _ <<<"$(legs "$everyday" DEBIT "$new")"
[[ "$(jq -r .status <<<"$(status "${idc:-x}")")" == PENDING_AUTH ]] && n3=1   # not sent, but its amount is kept until it expires
if [[ "$n1$n2$n3" =~ ^[0-9]+$ ]] && (( n2 >= 1 )); then today_sent=$((seeded + n1 * once + (n2 - 1) * repeat + n3 * new)); else today_sent="a number"; fi
expect "4. the limit counts what was sent on $today, and nothing of $yesterday" "$(used)" "$today_sent" "the first payment of the plan, $repeat, is not in it"
expect "3. one debit" "$(legs "$everyday" DEBIT "$new")" "1 1"
expect "the balance went down by these payments and nothing else" "$(( b0 - $(balance "$everyday") ))" "$((once + 2 * repeat + new))"
say "      what payments recorded for the plan (read only):"
[[ "$plan_id" =~ ^[A-Za-z0-9_-]+$ ]] && { pgq "select at, action, detail from payments.pay_standing_instruction_audit where instruction_id = '$plan_id' order by at"
  pgq "select occurrence, payment_id from payments.pay_standing_instruction_order where instruction_id = '$plan_id' order by occurrence"; }
demo_finish
