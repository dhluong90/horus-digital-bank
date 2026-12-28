#!/usr/bin/env bash
# Milestone 4 of the payments goal (#325): customers always know where their money is. A payment waits at the hub and the customer is
# told in plain words; a settled payment is asked back, the bank approves, the hub accepts and returns the money; the customer sees it
# and is alerted. One PASS or FAIL line per check.
#
#   1  the hub holds a payment pending (stand-in window): the customer is told "Pending" and not to pay again
#   2  the hub settles it: the receipt reads "Sent"
#   3  the customer asks for the payment back (recall, reason MISTAKE): 201, case REQUESTED
#   4  an operator approves, the recall goes to the hub and is ACCEPTED
#   5  the order becomes RETURNED once and one RETURN entry is booked next to the debit
#   6  the customer gets the alert PAYMENT_RETURNED
#   7  the receipt reads the returned state in words
#   8  an inbound credit alerts the customer (CREDIT_RECEIVED), the sender's name masked
#   9  the same hub message again gives one alert and one entry
#  10  a credit to an unknown account is accepted by the hub and alerts nobody
#  11  the operator recall queue called without its status answers 400
#
# Timing. The hub's stand-in window is opened and closed through the simulator control API, so no step waits for a real day. A recall the
# hub refuses is not shown: the hub's script is keyed by the end-to-end id, which is the payment id and is not known before the payment is sent.
#
# Expected today: this script encodes the behaviour the issues ask for. Check 11 fails on a main that answers 500 for the missing
# parameter and passes after the fix.
#
# Needs `make demo-up` running (edge 8080, payments 8082 on 127.0.0.1, hub 8092, Keycloak 8180), curl, jq, openssl, python3.
set -uo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/demo-lib.sh"

need_operator_port
step "0. Sign in"
open_session
ok "Satish is signed in through the edge" "Everyday $from"
c1=$((run % 90 + 10))
hubacct="$from"; [[ "$hubacct" =~ ^[0-9]{3}- ]] || hubacct="100-200001-1"
close_window() { hub DELETE /hub/v1/simulator/windows >/dev/null; }
demo_cleanup_hooks="close_window"

# ----------------------------------------------------------------------------------------------------------------------
step "1 and 2. Pending at the hub, then sent"
hub POST /hub/v1/simulator/windows '{"state":"STAND_IN","serviceLevels":["INSTANT"],"durationSeconds":300}' >/dev/null
expect "the hub is in a stand-in window for instant payments" "$http" 204
amt=$((1200 + c1))
id="$(pay_own "m4-$run-p1" "$amt")"
[[ -n "$id" ]] || die "the payment was not accepted (http $http $body)"
pending=no
for _ in $(seq 1 40); do
  s="$(status "$id")"
  [[ "$(jq -r .status <<<"$s")" == PENDING_AUTH ]] && { sign "$id"; sleep 2; }
  if receipt_text "$id" | grep -q 'has not confirmed it yet'; then pending=yes; break; fi
  sleep 2
done
text="$(receipt_text "$id")"
if [[ "$pending" == yes && "$text" == *"do not pay again"* ]]; then ok "the receipt says the receiving bank has not confirmed it and not to pay again" "$(grep -m1 -i pending <<<"$text")"
else bad "the receipt says the receiving bank has not confirmed it and not to pay again" "payment $id, receipt text: $(tr '\n' '|' <<<"$text" | cut -c1-300)"; fi
hub DELETE /hub/v1/simulator/windows >/dev/null
expect "the window closes and releases the held payment" "$http $(jq -r '(.released // 0) >= 1' <<<"$body")" "200 true"
sent=no
for _ in $(seq 1 40); do
  if receipt_text "$id" | grep -Eq '^Sent([^a-z]|$)'; then sent=yes; break; fi; sleep 2
done
expect "once the hub settles it the receipt reads Sent" "$sent" yes "$id $(receipt_text "$id" | tr '\n' '|' | cut -c1-200)"

# ----------------------------------------------------------------------------------------------------------------------
step "3 to 7. Ask for the payment back; the hub returns it"
# A step-up is asked only when the receipt says so (recallOptions.stepUpRequired), for the action RECALL_REQUEST.
api "$edge/v1/payments/$id/receipt" >/dev/null
su=""
if [[ "$(jq -r '.recallOptions.stepUpRequired // false' <<<"$body")" == true ]]; then su=",\"stepUpToken\":\"$(stepup RECALL_REQUEST "{\"paymentId\":\"$id\"}")\""; fi
api -H "Idempotency-Key: m4-$run-r1" -d "{\"reason\":\"MISTAKE\",\"evidence\":\"Paid the wrong person\"$su}" "$edge/v1/payments/$id/recall" >/dev/null
rid="$(jq -r '.recallId // empty' <<<"$body")"
expect "the recall request is accepted as a case" "$http $(jq -r '.status // empty' <<<"$body")" "201 REQUESTED" "${rid:-none}"
tokens
op "$maker" GET "/api/v1/payment-recalls/queue?status=REQUESTED" >/dev/null
expect "the operator queue lists the request" "$http $(jq -r --arg r "${rid:-x}" '[.data[]? | select(.recallId == $r)] | length' <<<"$body")" "200 1"
op "$maker" POST "/api/v1/payment-recalls/${rid:-x}:approve" '{"note":"Customer confirmed by phone"}' >/dev/null
# The process may already have sent the recall when the answer is built, so APPROVED or any later state of the progression is right.
expect_re "an operator approves the recall (APPROVED, or already SENT, ACCEPTED or REFUSED)" "$http $(jq -r '.status // empty' <<<"$body")" '^200 (APPROVED|SENT|ACCEPTED|REFUSED)$' "${rid:-none}"
rs=""
for _ in $(seq 1 45); do
  api "$edge/v1/payments/$id/recall" >/dev/null; rs="$(jq -r '.status // empty' <<<"$body")"
  [[ "$rs" == ACCEPTED || "$rs" == REFUSED ]] && break; sleep 2
done
expect "the recall went to the hub and the hub accepted it" "$rs" ACCEPTED "${rid:-none}"
returns=0
for _ in $(seq 1 45); do
  api "$edge/v1/payments/accounts/$from/activity?limit=50" >/dev/null
  returns="$(jq -r --argjson a "$amt" '[.data[]? | select(.entryType == "RETURN" and .amount.amountMinor == $a)] | length' <<<"$body")"
  (( ${returns:-0} >= 1 )) && break; sleep 2
done
expect "one RETURN entry of S\$$(printf '%d.%02d' $((amt / 100)) $((amt % 100))) is booked" "${returns:-0}" 1 "payment $id"
alerts=0
for _ in $(seq 1 30); do
  api "$edge/v1/payments/alerts?limit=100" >/dev/null
  alerts="$(jq -r --arg id "$id" '[.data[]? | select(.kind == "PAYMENT_RETURNED" and .topic == null and .paymentId == $id)] | length' <<<"$body")"
  (( ${alerts:-0} >= 1 )) && break; sleep 2
done
expect "the customer is alerted once: PAYMENT_RETURNED" "${alerts:-0}" 1 "$(jq -c '[.data[]? | select(.kind == "PAYMENT_RETURNED" and .topic == null)][0] | {title, body}' <<<"$body")"
text="$(receipt_text "$id")"
if [[ "$text" == *RETURNED* && "$text" == *"It came back"* ]]; then ok "the receipt reads the returned state in words" "$(grep -m1 'It came back' <<<"$text")"
else bad "the receipt reads the returned state in words" "receipt text: $(tr '\n' '|' <<<"$text" | cut -c1-300)"; fi

# ----------------------------------------------------------------------------------------------------------------------
step "8 to 10. Money arriving"
credit=$((5000 + run % 900)); msg="m4-$run-in"
received() { notifyq C-1001 | jq -r '[.items[]? | select(.template == "PAYMENT_RECEIVED")] | length' 2>/dev/null; }
told="$(received)"; told="${told:-0}"
hub POST /hub/v1/simulator/credits "{\"hubMessageId\":\"$msg\",\"accountId\":\"$hubacct\",\"amount\":$(money "$credit"),\"counterpartyNameMasked\":\"T** W*** M***\",\"serviceLevel\":\"INSTANT\"}" >/dev/null
expect "the hub accepts the credit advice" "$http" 202
n=0
for _ in $(seq 1 30); do
  api "$edge/v1/payments/alerts?limit=100" >/dev/null
  n="$(jq -r --argjson a "$credit" '[.data[]? | select(.kind == "CREDIT_RECEIVED" and .amount.amountMinor == $a)] | length' <<<"$body")"
  (( ${n:-0} >= 1 )) && break; sleep 2
done
expect "the customer is alerted: CREDIT_RECEIVED with the sender masked" "$n $(jq -r --argjson a "$credit" '[.data[]? | select(.kind == "CREDIT_RECEIVED" and .amount.amountMinor == $a)][0].counterpartyNameMasked // empty' <<<"$body")" "1 T** W*** M***"
sent=0
for _ in $(seq 1 30); do
  sent=$(( $(received || echo 0) - told )); (( sent >= 1 )) && break; sleep 2
done
expect "one message goes to the phone, with no amount and no name" "$sent $(notifyq C-1001 | jq -r '[.items[]? | select(.template == "PAYMENT_RECEIVED")][-1] | "\(.amount == null) \(.payeeNameMasked == null) \(.message)"')" \
  "1 true true You received money. Open Alerts in the app to see it."
hub POST /hub/v1/simulator/credits "{\"hubMessageId\":\"$msg\",\"accountId\":\"$hubacct\",\"amount\":$(money "$credit"),\"counterpartyNameMasked\":\"T** W*** M***\",\"serviceLevel\":\"INSTANT\"}" >/dev/null
sleep 6
api "$edge/v1/payments/alerts?limit=100" >/dev/null
n="$(jq -r --argjson a "$credit" '[.data[]? | select(.kind == "CREDIT_RECEIVED" and .amount.amountMinor == $a)] | length' <<<"$body")"
api "$edge/v1/payments/accounts/$from/activity?limit=50" >/dev/null
e="$(jq -r --argjson a "$credit" '[.data[]? | select(.direction == "CREDIT" and .amount.amountMinor == $a)] | length' <<<"$body")"
expect "the same hub message again leaves one alert and one entry" "$n $e" "1 1"
before="$(api "$edge/v1/payments/alerts?limit=100" | jq -r '.data | length')"
hub POST /hub/v1/simulator/credits "{\"hubMessageId\":\"m4-$run-nobody\",\"accountId\":\"999-000000-0\",\"amount\":$(money 7700)}" >/dev/null
accepted_http="$http"
sleep 6
after="$(api "$edge/v1/payments/alerts?limit=100" | jq -r '.data | length')"
expect "a credit to an unknown account is accepted by the hub and alerts nobody" "$accepted_http $((after - before))" "202 0"

# ----------------------------------------------------------------------------------------------------------------------
step "11. The operator recall queue needs its status"
op "$maker" GET /api/v1/payment-recalls/queue >/dev/null
expect "the queue without status answers 400 VALIDATION_FAILED, not 500" "$http $(jq -r '.code // empty' <<<"$body")" "400 VALIDATION_FAILED"
demo_finish
