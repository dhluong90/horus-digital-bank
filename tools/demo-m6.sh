#!/usr/bin/env bash
# Overseas payments at the edge, the way the app does them (#333 to #336, #338):
#   1. Satish asks for a firm rate to send USD 1,000 by SWIFT and sees the fee for each way of paying it (OUR, SHA, BEN).
#   2. He asks for a rate to pay an Indian mobile number by PayNow and sees the country's one-payment cap (demo value S$1,000.00).
#   3. A rate for more than the cap is refused with CORRIDOR_CAP_EXCEEDED, so nothing is quoted past what can be sent.
#   4. He places the SWIFT order on the firm rate. The same key again returns the same payment. He is shown the beneficiary masked, a
#      sign with a stale view is refused (409 CASE_CHANGED), and he signs the view he confirmed with Face ID.
#   5. A rate that lapses while the order waits for the signature is refused when it is signed: REJECTED with FX_QUOTE_EXPIRED and
#      fixed words (the script waits out the rate's life, about a minute).
#   6. The hub's clock is moved by a day, then another (simulator control, hub 1.4.0): the tracking shows the money at the intermediary
#      bank, then credited. The app never sees a raw hub status, and no digest or account number is in any answer.
# Corridor caps, fees and purposes are DEMO VALUES from the payments profile; the real levels are the product owner's decision.
# Needs `make demo` running (edge 8080, payment-process, payment-hub-acl 8092, Keycloak 8180), curl and jq. The payment process and
# payments each need the creditor key file (PROCESS_CREDITOR_KEYS_FILE, PAYMENTS_CREDITOR_KEYS_FILE, ADR-0014) mounted with the same key;
# without it the order is refused with 503 and step 4 fails at once. Compose mounts the dev keys from tools/gen-dev-creditor-keys.sh; this
# script runs the generator first when the file is missing (the stack must then be started again, `make demo`, to mount it).
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
if [[ ! -s "$root/deploy/compose/keys/creditor-keys.properties" ]]; then
  "$root/tools/gen-dev-creditor-keys.sh"
  echo "NOTE: the dev creditor keys were just created; start the stack again (make demo) so payments and payment-process mount them." >&2
fi
edge="${EDGE_URL:-http://localhost:8080}"
hub="${PAYMENT_HUB_ACL_URL:-http://localhost:8092}"
kc="${KEYCLOAK_URL:-http://localhost:8180}/realms/horus-bank/protocol/openid-connect/token"
code="${IAM_STEP_UP_SIMULATED_CODE:-246810}"
jar="$(mktemp)"; hdr="$(mktemp)"; trap 'rm -f "$jar" "$hdr"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }
# The edge lets one caller send 10 commands (POST) a minute and answers 429 after that (EDGE_COMMANDS_PER_MINUTE, a control kept on in
# the demo). This run sends more than 10, so it counts its own commands (in a file, as the calls run in sub-shells) and waits for the
# window to pass before the 10th. The window is counted from our first command, which is never later than the edge's.
# The count is kept in a fixed file shared with demo-lib.sh, so a run straight after demo-m5 waits instead of meeting a 429.
pace_file="${TMPDIR:-/tmp}/horus-demo-pace-$(id -u)"; [[ -f "$pace_file" ]] || echo "0 0" > "$pace_file"
pace() {
  local start n now; read -r start n < "$pace_file"; now="$(date +%s)"
  if (( now - start >= 60 )); then start="$now"; n=0; fi
  if (( n >= 9 )); then sleep $(( start + 62 - now )); start="$(date +%s)"; n=0; fi
  echo "$start $((n + 1))" > "$pace_file"
}
api() { # repeats a 429 with a growing wait (the edge asks for about 31 s)
  local a i out code; for a in "$@"; do [[ "$a" == -d ]] && pace; done
  for i in 1 2 3 4 5; do
    out="$(curl -sS -w '\n%{http_code}' -b "$jar" -H 'Content-Type: application/json' "$@")"; code="${out##*$'\n'}"
    [[ "$code" == 429 ]] || break; sleep $((20 + i * 10))
  done
  printf '%s' "${out%$'\n'*}"
}

pace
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

# The hub's clock only moves forward (step 6 moves it two days) and quotes carry its time. A stack that already ran this script has a
# clock days ahead of real time, and step 5 would wait for a rate that never lapses; stop with the way out instead.
ahead=$(( $(echo "$q" | jq -r '.expiresAt | sub("\\.[0-9]+Z$"; "Z") | fromdateiso8601') - $(date +%s) ))
(( ahead < 600 )) || fail "the hub's clock is $ahead s ahead of real time (an earlier run of this script moved it, and it never goes back). Start a clean stack: docker compose -f deploy/compose.yml down -v && make demo-up"
q="$(quote b SG_XB_PAYNOW IN INR 5000000)"
[[ -n "$(echo "$q" | jq -r '.quoteId // empty')" ]] || fail "no PayNow quote: $q"
echo "OK: 2 PayNow INR 50,000.00 quoted, converted $(echo "$q" | jq -c .convertedAmount), valid until $(echo "$q" | jq -r .expiresAt)"

q="$(quote c SG_XB_PAYNOW IN INR 99999900)"
[[ "$(echo "$q" | jq -r .code)" == CORRIDOR_CAP_EXCEEDED ]] || fail "cap not enforced: $q"
echo "OK: 3 cap    a rate over the corridor cap is refused with CORRIDOR_CAP_EXCEEDED"

# The simulated hub's control API, called with the demo client (never through the edge).
acl="$(curl -sS -d grant_type=client_credentials -d client_id=acl-demo -d "client_secret=${ACL_DEMO_CLIENT_SECRET:-horus-acl-demo}" "$kc" | jq -r .access_token)"
[[ -n "$acl" && "$acl" != null ]] || fail "no hub control token"
advance() { # seconds -> clock after the move
  curl -sS -H "Authorization: Bearer $acl" -H 'Content-Type: application/json' -d "{\"durationSeconds\":$1}" "$hub/hub/v1/simulator/clock:advance"
}
order() { # key quoteJson debitMinor -> paymentId (headers of the answer in $hdr)
  api -D "$hdr" -H "Idempotency-Key: m6-$run-$1" -d "{\"type\":\"SG_SWIFT_OUT\",\"fromAccountId\":\"$from\",\
\"amount\":{\"currency\":\"SGD\",\"amountMinor\":$3},\"reference\":\"Supplier invoice\",\
\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"US\",\"beneficiary\":{\"name\":\"Anand Kumar\",\"accountNumber\":\"123456789012\",\
\"address\":{\"townName\":\"New York\",\"country\":\"US\"}},\"bank\":{\"bic\":\"CHASUS33\",\"localClearingCode\":\"021000021\"},\
\"quoteId\":\"$(echo "$2" | jq -r .quoteId)\",\"creditAmount\":{\"currency\":\"USD\",\"amountMinor\":100000},\"chargeBearer\":\"SHA\",\"purposeCode\":\"SUPP\"}}" \
    "$edge/v1/payments" | jq -r '.paymentId // .code'
}
status() { api "$edge/v1/payments/$1"; }
waitfor() { # paymentId jq-filter seconds -> status json where the filter is true
  local s
  for _ in $(seq 1 "$3"); do s="$(status "$1")"; [[ "$(echo "$s" | jq -r "$2")" == true ]] && { echo "$s"; return; }; sleep 1; done
  fail "payment $1 never reached: $2 ($(echo "$s" | jq -c '{status,reasonCode}'))"
}

# 4. Place the SWIFT order on a firm rate, confirm the masked beneficiary, sign.
q="$(quote d SG_SWIFT_OUT US USD 100000)"
debit="$(echo "$q" | jq '[.feeOptions[] | select(.chargeBearer=="SHA")][0].total.amountMinor')"
[[ "$debit" =~ ^[0-9]+$ ]] || fail "no SHA total in the quote: $q"
id="$(order e "$q" "$debit")"; [[ "$id" == pmt_* ]] || fail "SWIFT order not accepted: $id"
again="$(order e "$q" "$debit")"
[[ "$again" == "$id" ]] && grep -qi '^idempotency-replayed: true' "$hdr" || fail "the same key did not return the same payment ($id, $again)"
# On a stack that already ran this script, the same amount to the same beneficiary inside the duplicate window is a repeat: the app
# warns first and the customer confirms it. The first run on a fresh stack goes straight to the signature.
s="$(waitfor "$id" '.status=="PENDING_AUTH" or .duplicate != null' 60)"
if [[ "$(echo "$s" | jq -r '.duplicate != null')" == true ]]; then
  api -H "Idempotency-Key: m6-$run-e2" -d '{"confirmed":true}' "$edge/v1/payments/$id/duplicate-answer" >/dev/null
  s="$(waitfor "$id" '.status=="PENDING_AUTH"' 60)"
fi
[[ "$(echo "$s" | jq -r .creditor.nameMasked)" == "A*** K***" ]] || fail "beneficiary not shown masked: $(echo "$s" | jq -c .creditor)"
[[ "$(echo "$s" | jq -r .creditor.accountMasked)" == *9012 ]] || fail "account not masked: $(echo "$s" | jq -c .creditor)"
echo "$s" | grep -Eq 'Anand|123456789012|OVERSEAS1|creditorRef' && fail "an unmasked beneficiary or a reference reached the app"
version="$(echo "$s" | jq -r .creditor.caseVersion)"
dollars="$(awk -v m="$debit" 'BEGIN { printf "%.2f", m / 100 }')"
echo "OK: 4a order  $id SWIFT USD 1,000.00 for S\$$dollars (SHA), same key returned the same payment, beneficiary shown $(echo "$s" | jq -r '"\(.creditor.nameMasked) \(.creditor.accountMasked), \(.creditor.country)"')"

stale="$(api -o /dev/null -w '%{http_code}' -H "Idempotency-Key: m6-$run-g" -d "{\"action\":\"PAYMENT_ORDER_SIGN\",\"method\":\"PASSKEY\",\"binding\":{\"paymentId\":\"$id\",\"caseVersion\":\"stale\"}}" "$edge/v1/payments/step-ups")"
[[ "$stale" == 409 ]] || fail "a stale view was not refused ($stale)"
challenge="$(api -H "Idempotency-Key: m6-$run-h" -d "{\"action\":\"PAYMENT_ORDER_SIGN\",\"method\":\"PASSKEY\",\"binding\":{\"paymentId\":\"$id\",\"caseVersion\":\"$version\"}}" \
  "$edge/v1/payments/step-ups")"
[[ "$(echo "$challenge" | jq -r .challengeId)" == sup_* ]] || fail "no step-up challenge: $challenge"
echo "$challenge" | grep -Eq 'Anand|123456789012|OVERSEAS1' && fail "the challenge carries the beneficiary or the reference"
token="$(api -H "Idempotency-Key: m6-$run-v" -d "{\"proof\":\"$code\"}" "$edge/v1/payments/step-ups/$(echo "$challenge" | jq -r .challengeId)/verify" | jq -r .stepUpToken)"
[[ "$token" == sut_* ]] || fail "step-up not verified"
http="$(api -o /dev/null -w '%{http_code}' -H "Idempotency-Key: m6-$run-s" -d "{\"stepUpToken\":\"$token\"}" "$edge/v1/payments/$id/step-up")"
[[ "$http" == 202 ]] || fail "the approval was not delivered ($http)"
echo "OK: 4b sign   a stale view was refused with 409 CASE_CHANGED; the confirmed view was signed with Face ID"

sent="$id" # the order of step 4, whose money the tracking follows in step 6
# 5. A rate that lapses while the order waits for the signature is refused with the fixed words. This runs before the hub's clock is
# moved: payments judges the rate by its own clock, and a hub clock a day ahead would carry every new rate a day past it.
q="$(quote f SG_SWIFT_OUT US USD 100000)"
debit="$(echo "$q" | jq '[.feeOptions[] | select(.chargeBearer=="SHA")][0].total.amountMinor')"
id="$(order i "$q" "$debit")"; [[ "$id" == pmt_* ]] || fail "order on a second rate not accepted for the process: $id"
# The same amount to the same beneficiary a minute after step 4 is a repeat: the app warns first and the customer confirms it (as in
# demo-m2).
waitfor "$id" '.duplicate != null' 60 >/dev/null
api -H "Idempotency-Key: m6-$run-j" -d '{"confirmed":true}' "$edge/v1/payments/$id/duplicate-answer" >/dev/null
s="$(waitfor "$id" '.status=="PENDING_AUTH"' 60)"
version="$(echo "$s" | jq -r .creditor.caseVersion)"
expires="$(echo "$q" | jq -r '.expiresAt | sub("\\.[0-9]+Z$"; "Z") | fromdateiso8601')"
while (( $(date +%s) <= expires + 1 )); do sleep 2; done # the customer takes longer than the rate lives
challenge="$(api -H "Idempotency-Key: m6-$run-k" -d "{\"action\":\"PAYMENT_ORDER_SIGN\",\"method\":\"PASSKEY\",\"binding\":{\"paymentId\":\"$id\",\"caseVersion\":\"$version\"}}" \
  "$edge/v1/payments/step-ups")"
token="$(api -H "Idempotency-Key: m6-$run-l" -d "{\"proof\":\"$code\"}" "$edge/v1/payments/step-ups/$(echo "$challenge" | jq -r .challengeId)/verify" | jq -r .stepUpToken)"
[[ "$token" == sut_* ]] || fail "step-up not verified for the lapsed rate"
api -o /dev/null -H "Idempotency-Key: m6-$run-m" -d "{\"stepUpToken\":\"$token\"}" "$edge/v1/payments/$id/step-up"
s="$(waitfor "$id" '.status=="REJECTED"' 60)"
[[ "$(echo "$s" | jq -r .reasonCode)" == FX_QUOTE_EXPIRED ]] || fail "lapsed rate: $(echo "$s" | jq -c '{status,reasonCode}')"
[[ "$(echo "$s" | jq -r .reasonMessage)" == "The rate has run out."* ]] || fail "wording: $(echo "$s" | jq -r .reasonMessage)"
echo "OK: 5 expired $id REJECTED FX_QUOTE_EXPIRED: $(echo "$s" | jq -r .reasonMessage)"

# 6. The hub's clock moves; the tracking follows.
id="$sent"
track() { api "$edge/v1/payments/$id/tracking"; }
for _ in $(seq 1 60); do [[ "$(track | jq '[.steps[].step] | length')" -ge 1 ]] && break; sleep 1; done
[[ "$(track | jq -r '.steps[0].step')" == SENT ]] || fail "tracking does not start at SENT: $(track | jq -c .)"
advance 86400 >/dev/null
for _ in $(seq 1 30); do [[ "$(track | jq -r '[.steps[].step] | index("AT_INTERMEDIARY")')" != null ]] && break; sleep 1; done
[[ "$(track | jq -r '[.steps[].step] | index("AT_INTERMEDIARY")')" != null ]] || fail "no AT_INTERMEDIARY after a day: $(track | jq -c .steps)"
advance 86400 >/dev/null
for _ in $(seq 1 30); do [[ "$(track | jq -r '[.steps[].step] | index("CREDITED")')" != null ]] && break; sleep 1; done
t="$(track)"
[[ "$(echo "$t" | jq -r '[.steps[].step] | index("CREDITED")')" != null ]] || fail "no CREDITED after two days: $(echo "$t" | jq -c .steps)"
[[ "$(echo "$t" | jq '[.steps[].sequence] == ([.steps[].sequence] | sort)')" == true ]] || fail "tracking steps went backwards"
[[ "$(echo "$t" | jq '[.steps[].step] | all(. == "SENT" or . == "IN_PROGRESS" or . == "AT_INTERMEDIARY" or . == "CREDITED")')" == true ]] || fail "a raw hub step reached the app"
echo "OK: 6 track   $(echo "$t" | jq -r '[.steps[] | "\(.step)"] | join(" > ")') after the hub clock moved two days"

