#!/usr/bin/env bash
# One command for the whole payments demo (#341): the stack, the seed, the reset, six fault scenes and the M3 to M6 suite.
#
#   tools/demo-payments.sh up                 fresh clone to a running stack (make demo-up), then check Satish, both operators and the hub
#   tools/demo-payments.sh reset              drop every volume and start again from the seed data (down -v, then up)
#   tools/demo-payments.sh check              the readiness check alone: Satish signs in, op-maker and op-checker get tokens, the hub answers
#   tools/demo-payments.sh hub-reset          the cheap reset: the hub forgets its orders, scripts, windows and mandates; the payments data stays
#   tools/demo-payments.sh scene <name>       play one scene (names below); `scene list` prints them, `scene all` plays all seven
#   tools/demo-payments.sh suite [--fresh]    run demo-m3, demo-m4, demo-m5, demo-m6 (m6 last: it moves the hub clock for good); --fresh resets the stack first
#   tools/demo-payments.sh full               reset, the seven scenes, then the suite: the acceptance run from a clean state
#
# Scenes. Six are fault scenes driven by the hub's simulator control API (/hub/v1/simulator, client acl-demo) and the app's own calls; no data is edited.
#   no-answer       the hub never answers a submission (NOT_RECEIVED): the payment is not shown as sent and lands in the repair queue
#   hub-reject      the hub rejects at submission (REJECT_AT_SUBMIT, AM04): the customer sees a rejection in words
#   return-after-settle   the hub settles, then returns the money (RETURN_AFTER_SETTLEMENT, AC04): a RETURN entry, an alert, the receipt in words
#   inbound-credit  the hub announces a credit into Satish's account: one alert, one activity entry
#   edda-request    a biller asks Satish for a direct debit (eDDA mandate request): it reaches him as PENDING_APPROVAL
#   fx-expiry       a firm rate lapses while a SWIFT order waits for the signature: REJECTED with FX_QUOTE_EXPIRED (about 2 minutes of waiting; the
#                   simulator has no control over the FX rate, so the rate's own life runs out)
#   config-change   acceptance case AT-23 (#344): a payment type's limit and wording are changed in the pay-limits rule set at run time (the
#                   rule engine's import, request-publish and approve, by maker then checker; no code, no rebuild, no restart); the next
#                   payment follows the new version; the original version is then published again
# A hub script is keyed by the end-to-end id, which is only known once the payment exists. So a scene creates a payment that waits for the
# customer's signature, reads its end-to-end id from the operator payment search, scripts the hub, then signs.
#
# Secrets: none beyond the dev keys that tools/gen-dev-creditor-keys.sh writes (git-ignored) and the demo credentials in deploy/ that
# demo-lib.sh reads from the environment with their demo defaults. Needs JDK 25, Maven 3.9, Node 22, Docker with Compose v2 for up and reset;
# curl, jq, openssl, python3 for everything.
set -uo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/demo-lib.sh"

# The trap of demo-lib.sh runs this by name. Here a cleanup hook that fails (a rule set that could not be put back) says so on stderr and
# makes the script exit non-zero, where the shared helper stays quiet.
demo_cleanup() {
  local h bad=0
  for h in $demo_cleanup_hooks; do "$h" >/dev/null || { printf 'FAIL: cleanup %s did not complete\n' "$h" >&2; bad=1; }; done
  rm -rf "$work"
  (( bad == 0 )) || exit 1
}

compose=(docker compose -f "$demo_root/deploy/compose.yml" -f "$demo_root/deploy/compose.operator-port.yml")
scenes="no-answer hub-reject return-after-settle inbound-credit edda-request fx-expiry config-change"

usage() { sed -n '2,23p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 2; }

# ---- the stack ----------------------------------------------------------------------------------------------------------
stack_up() {
  need docker
  step "Bring the stack up (make demo-up)"
  make -C "$demo_root" demo-up || die "make demo-up failed"
  check_ready
}
stack_reset() {
  need docker
  step "Reset: drop every volume, set deploy/.env aside (backed up), then bring the stack up again"
  # demo-m2.sh writes deploy/.env (git-ignored) and leaves cooling-off switched on in it. A fresh clone has no such file and the compose
  # defaults apply, so the reset puts that state back. The file may hold a developer's own overrides, so it is moved aside, not deleted.
  if [[ -f "$demo_root/deploy/.env" ]]; then
    local bak="$demo_root/deploy/.env.bak-$(date +%Y%m%d-%H%M%S)"
    mv "$demo_root/deploy/.env" "$bak" || die "could not back up deploy/.env"
    printf "NOTE: deploy/.env was moved aside, not deleted: %s\n" "$bak"
  fi
  "${compose[@]}" down -v || die "docker compose down -v failed"
  stack_up
}
check_ready() { # the seed is loaded by the services and the Keycloak realm at start; this proves it
  step "Readiness: Satish, the operators and the hub"
  local i
  for i in $(seq 1 30); do
    if signin 2>/dev/null; then from="$(api "$edge/v1/accounts" | jq -r '.data[]? | select(.name=="Everyday") | .accountId')"; [[ -n "$from" ]] && break; fi
    sleep 2
  done
  [[ -n "${from:-}" ]] || die "Satish cannot sign in or has no Everyday account (the seed is not loaded)"
  ok "Satish is signed in and holds his Everyday account" "$from"
  need_operator_port
  tokens
  ok "op-maker and op-checker signed in" "payments operator API at $payments"
  local cfg; cfg="$(curl -s --max-time 5 "$back_office/config.json" || true)"
  expect "the back office answers and names its client" "$(jq -r '.clientId // "none"' <<<"$cfg" 2>/dev/null)" "payments-operator" \
    "$back_office  maker op-maker / ${OPERATOR_MAKER_PASSWORD:-Maker-demo-1}  checker op-checker / ${OPERATOR_CHECKER_PASSWORD:-Checker-demo-1}"
  hub GET /hub/v1/simulator >/dev/null
  expect "the hub's simulator control API answers" "$http" 200 "$(jq -c '{mode: (.mode // null)}' <<<"$body" 2>/dev/null)"
}
hub_reset() {
  hub DELETE /hub/v1/simulator/windows >/dev/null
  hub POST /hub/v1/simulator:reset >/dev/null
  [[ "$http" == 200 || "$http" == 204 ]] || die "the hub did not reset (http $http $body)"
}

# ---- helpers for the scenes ---------------------------------------------------------------------------------------------
# A payment to another bank that waits for the signature, so the hub can be scripted before it is sent.
# Each scene uses its own beneficiary and amount, so no repeat warning stands in the way.
pay_waiting() { # key amountMinor beneficiaryAccount -> paymentId, waits for PENDING_AUTH
  local id s
  id="$(api -H "Idempotency-Key: $1" -d "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"$from\",\"amount\":$(money "$2"),\
\"creditorAccount\":{\"accountNumber\":\"$3\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},\"reference\":\"Demo\"}" "$edge/v1/payments" | jq -r '.paymentId // empty')"
  [[ -n "$id" ]] || die "the payment was not accepted (http $http $body)"
  s="$(waitfor "$id" 60 '.status == "PENDING_AUTH" or .duplicate != null')"
  if [[ "$(jq -r '.duplicate != null' <<<"$s")" == true ]]; then
    api -o /dev/null -H "Idempotency-Key: su-$run-$RANDOM" -d '{"confirmed":true}' "$edge/v1/payments/$id/duplicate-answer"
    s="$(waitfor "$id" 60 '.status == "PENDING_AUTH"')"
  fi
  [[ "$(jq -r .status <<<"$s")" == PENDING_AUTH ]] || die "payment $id does not wait for the signature (it reads $(brief "$s")), so the hub cannot be scripted in time"
  printf '%s' "$id"
}
e2e_of() { # paymentId -> end-to-end id, read from the operator payment search (it is the payment id for a new order)
  op "$checker" GET "/api/v1/ops/payments?reference=$1" >/dev/null
  jq -r --arg p "$1" '[.data[]? | select(.paymentId == $p)][0].endToEndId // empty' <<<"$body"
}
script_hub() { # paymentId scenarioJsonFields -> scripts the hub for that payment
  local e; e="$(e2e_of "$1")"
  [[ -n "$e" ]] || die "no end-to-end id for $1 in the operator search: $(cut -c1-300 <<<"$body")"
  hub POST /hub/v1/simulator/scripts "{\"endToEndId\":\"$e\",$2}" >/dev/null
  [[ "$http" == 204 ]] || die "the hub refused the script (http $http $body)"
  printf '%s' "$e"
}
alert_count() { # jq-select over data[] of the alerts list
  api "$edge/v1/payments/alerts?limit=100" >/dev/null; jq -r "[.data[]? | select($1)] | length" <<<"$body"
}
begin_scene() { open_session; need_operator_port; tokens; c1=$((run % 90 + 10)); }

# ---- the scenes ---------------------------------------------------------------------------------------------------------
scene_no_answer() {
  step "Scene no-answer: the hub never answers the submission"
  begin_scene
  local id e s found="" i
  id="$(pay_waiting "pp-$run-na" $((100100 + c1)) "7700$run")" || exit 1
  e="$(script_hub "$id" '"scenario":"NOT_RECEIVED"')" || exit 1
  ok "the hub is scripted not to answer $e" "payment $id waits for the signature"
  sign "$id"
  for i in $(seq 1 60); do
    op "$checker" GET "/api/v1/repair-cases?status=OPEN&limit=100" >/dev/null
    found="$(jq -c --arg p "$id" '[.data[]? | select(.paymentId == $p)][0] // empty' <<<"$body")"
    [[ -n "$found" ]] && break; sleep 3
  done
  s="$(status "$id")"
  expect_re "the customer is not told it was sent" "$(brief "$s")" '^(PENDING|PROCESSING|UNKNOWN|IN_PROGRESS)' "$(jq -c '{status,reasonCode}' <<<"$s")"
  expect "the payment lands in the repair queue" "${found:+case}" case "$(jq -c '{caseId,kind,reasonCode}' <<<"${found:-null}")"
}
scene_hub_reject() {
  step "Scene hub-reject: the hub rejects at submission (AM04)"
  begin_scene
  local id e s
  id="$(pay_waiting "pp-$run-hr" $((100200 + c1)) "7701$run")" || exit 1
  e="$(script_hub "$id" '"scenario":"REJECT_AT_SUBMIT","isoReasonCode":"AM04"')" || exit 1
  ok "the hub is scripted to reject $e with AM04" "payment $id"
  sign "$id"
  s="$(waitfor "$id" 90 '.status == "REJECTED"')"
  expect "the customer sees the payment rejected" "$(jq -r .status <<<"$s")" REJECTED "$(jq -c '{status,reasonCode,reasonMessage}' <<<"$s")"
}
scene_return_after_settle() {
  step "Scene return-after-settle: the hub settles, then returns the money (AC04)"
  begin_scene
  local id e s amt text i returns=0 alerts=0
  amt=$((100300 + c1))
  id="$(pay_waiting "pp-$run-ra" "$amt" "7702$run")" || exit 1
  e="$(script_hub "$id" '"scenario":"RETURN_AFTER_SETTLEMENT","isoReasonCode":"AC04","delaySeconds":6')" || exit 1
  ok "the hub is scripted to settle and then return $e" "payment $id"
  sign "$id"
  for i in $(seq 1 45); do
    api "$edge/v1/payments/accounts/$from/activity?limit=50" >/dev/null
    returns="$(jq -r --argjson a "$amt" '[.data[]? | select(.entryType == "RETURN" and .amount.amountMinor == $a)] | length' <<<"$body")"
    (( ${returns:-0} >= 1 )) && break; sleep 2
  done
  expect "one RETURN entry is booked" "${returns:-0}" 1 "payment $id, amount $amt"
  for i in $(seq 1 30); do
    alerts="$(alert_count ".kind == \"PAYMENT_RETURNED\" and .topic == null and .paymentId == \"$id\"")"
    (( ${alerts:-0} >= 1 )) && break; sleep 2
  done
  expect "the customer is alerted once: PAYMENT_RETURNED" "${alerts:-0}" 1
  text="$(receipt_text "$id")"
  if [[ "$text" == *"It came back"* ]]; then ok "the receipt reads the returned state in words" "$(grep -m1 'It came back' <<<"$text")"
  else bad "the receipt reads the returned state in words" "$(tr '\n' '|' <<<"$text" | cut -c1-300)"; fi
}
scene_inbound_credit() {
  step "Scene inbound-credit: money arrives from another bank"
  begin_scene
  local credit msg n=0 i hubacct
  hubacct="$from"; [[ "$hubacct" =~ ^[0-9]{3}- ]] || hubacct="100-200001-1"
  credit=$((5000 + run % 900)); msg="pp-$run-in"
  hub POST /hub/v1/simulator/credits "{\"hubMessageId\":\"$msg\",\"accountId\":\"$hubacct\",\"amount\":$(money "$credit"),\"counterpartyNameMasked\":\"T** W*** M***\",\"serviceLevel\":\"INSTANT\"}" >/dev/null
  expect "the hub accepts the credit advice" "$http" 202
  for i in $(seq 1 30); do
    n="$(alert_count ".kind == \"CREDIT_RECEIVED\" and .amount.amountMinor == $credit")"
    (( ${n:-0} >= 1 )) && break; sleep 2
  done
  expect "Satish is alerted once" "${n:-0}" 1 "credit of $credit minor units"
  hub POST /hub/v1/simulator/credits "{\"hubMessageId\":\"$msg\",\"accountId\":\"$hubacct\",\"amount\":$(money "$credit"),\"counterpartyNameMasked\":\"T** W*** M***\",\"serviceLevel\":\"INSTANT\"}" >/dev/null
  sleep 4
  expect "the same hub message again adds no second alert" "$(alert_count ".kind == \"CREDIT_RECEIVED\" and .amount.amountMinor == $credit")" 1
}
scene_edda_request() {
  step "Scene edda-request: a biller asks Satish for a direct debit"
  begin_scene
  local mid i mine="" hubacct
  hubacct="$from"; [[ "$hubacct" =~ ^[0-9]{3}- ]] || hubacct="100-200001-1"
  hub POST /hub/v1/simulator/mandate-requests "{\"customerId\":\"C-1001\",\"accountId\":\"$hubacct\",\"billerId\":\"B-INS-0042\",\"billerName\":\"Harbour Life Insurance\",\"billerReference\":\"POL-$run\",\"requestedLimit\":$(money 30000)}" >/dev/null
  mid="$(jq -r '.mandateId // empty' <<<"$body")"
  expect "the hub raised a mandate request" "$http" 201 "$mid"
  for i in $(seq 1 20); do
    api "$edge/v1/payments/direct-debits" >/dev/null
    mine="$(jq -c --arg id "$mid" '[.directDebits[]? | select(.mandateId == $id and .status == "PENDING_APPROVAL")][0] // empty' <<<"$body")"
    [[ -n "$mine" ]] && break; sleep 2
  done
  expect "the request reaches Satish as PENDING_APPROVAL" "${mine:+waiting}" waiting "$(jq -c '{mandateId,billerName,status}' <<<"${mine:-null}")"
  say "      Left pending for the presenter: approve it in the app with Face ID, or run tools/demo-m3.sh."
}
scene_fx_expiry() {
  step "Scene fx-expiry: the rate lapses while the order waits for the signature"
  begin_scene
  local q debit id s version challenge token expires usd ahead
  # demo-m6 moves the hub's clock forward for good. A rate is judged by the system clock of payments, so a hub clock that runs ahead
  # puts the end of the rate's life days away.
  ahead="$(hub GET /hub/v1/simulator | jq -r '.hub | capture("clock=(?<c>[^ ]+)").c | sub("\\.[0-9]+Z$"; "Z") | fromdateiso8601 - now | floor')"
  [[ "$ahead" =~ ^-?[0-9]+$ ]] && (( ahead < 30 )) || die "the hub's clock runs ${ahead:-?} seconds ahead of real time (a clock move of demo-m6 or a scene is permanent): run 'tools/demo-payments.sh reset' first"
  usd=$((100000 + c1))
  q="$(api -H "Idempotency-Key: pp-$run-fxq" -d "{\"paymentType\":\"SG_SWIFT_OUT\",\"debtorAccount\":{\"accountId\":\"$from\"},\"country\":\"US\",\
\"creditAmount\":{\"currency\":\"USD\",\"amountMinor\":$usd}}" "$edge/v1/payments/fx-quotes")"
  debit="$(jq '[.feeOptions[]? | select(.chargeBearer=="SHA")][0].total.amountMinor' <<<"$q")"
  [[ "$debit" =~ ^[0-9]+$ ]] || die "no SHA total in the quote: $q"
  ok "a firm rate is quoted" "USD $((usd / 100)).$((usd % 100)) at $(jq -r .rate <<<"$q"), valid until $(jq -r .expiresAt <<<"$q")"
  id="$(api -H "Idempotency-Key: pp-$run-fxo" -d "{\"type\":\"SG_SWIFT_OUT\",\"fromAccountId\":\"$from\",\"amount\":$(money "$debit"),\"reference\":\"Supplier invoice\",\
\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"US\",\"beneficiary\":{\"name\":\"Anand Kumar\",\"accountNumber\":\"123456789012\",\
\"address\":{\"townName\":\"New York\",\"country\":\"US\"}},\"bank\":{\"bic\":\"CHASUS33\",\"localClearingCode\":\"021000021\"},\
\"quoteId\":\"$(jq -r .quoteId <<<"$q")\",\"creditAmount\":{\"currency\":\"USD\",\"amountMinor\":$usd},\"chargeBearer\":\"SHA\",\"purposeCode\":\"SUPP\"}}" \
    "$edge/v1/payments" | jq -r '.paymentId // empty')"
  [[ "$id" == pmt_* ]] || die "the SWIFT order was not accepted (http $http $body)"
  s="$(waitfor "$id" 60 '.status == "PENDING_AUTH" or .duplicate != null')"
  if [[ "$(jq -r '.duplicate != null' <<<"$s")" == true ]]; then
    api -o /dev/null -H "Idempotency-Key: su-$run-$RANDOM" -d '{"confirmed":true}' "$edge/v1/payments/$id/duplicate-answer"
    s="$(waitfor "$id" 60 '.status == "PENDING_AUTH"')"
  fi
  version="$(jq -r .creditor.caseVersion <<<"$s")"
  [[ "$(jq -r .status <<<"$s")" == PENDING_AUTH ]] || die "the SWIFT order does not wait for the signature: $(brief "$s")"
  expires="$(jq -r '.expiresAt | sub("\\.[0-9]+Z$"; "Z") | fromdateiso8601' <<<"$q")"
  say "      Waiting for the rate to run out (until $(jq -r .expiresAt <<<"$q"))."
  while (( $(date +%s) <= expires + 1 )); do sleep 2; done
  challenge="$(api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"action\":\"PAYMENT_ORDER_SIGN\",\"method\":\"PASSKEY\",\"binding\":{\"paymentId\":\"$id\",\"caseVersion\":\"$version\"}}" "$edge/v1/payments/step-ups")"
  token="$(api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"proof\":\"$code\"}" "$edge/v1/payments/step-ups/$(jq -r .challengeId <<<"$challenge")/verify" | jq -r .stepUpToken)"
  [[ "$token" == sut_* ]] || die "step-up not verified: $challenge"
  api -o /dev/null -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"stepUpToken\":\"$token\"}" "$edge/v1/payments/$id/step-up"
  s="$(waitfor "$id" 60 '.status == "REJECTED"')"
  expect "the lapsed rate is refused: FX_QUOTE_EXPIRED" "$(jq -r .reasonCode <<<"$s")" FX_QUOTE_EXPIRED "$id"
  expect_re "the customer reads it in fixed words" "$(jq -r '.reasonMessage // ""' <<<"$s")" '^The rate has run out' "$(jq -r .reasonMessage <<<"$s")"
}

# ---- the rule engine's version flow, for the config-change scene --------------------------------------------------------
# The engine cockpit of payment-process (dev profile, published on 127.0.0.1:8081 for the demo) serves the rule engine's REST API at
# /api/bpm/rules/v1 to a signed-in operator session only. The demo users are `maker` (rules:author) and `checker` (rules:approve), both with
# HORUS_DEMO_PASSWORD. Nothing here is granted outside the dev profile.
rules_base="${PAYMENT_PROCESS_COCKPIT_URL:-http://127.0.0.1:8081}"
rules_api="$rules_base/api/bpm/rules/v1/rule-sets/pay-limits"
rules_signin() { # user -> a session cookie file in $work
  local cj="$work/rj-$1" x me
  : > "$cj"
  curl -sS -c "$cj" -b "$cj" -o /dev/null "$rules_base/login" || die "payment-process cockpit is not reachable at $rules_base"
  x="$(awk '$6=="XSRF-TOKEN"{print $7}' "$cj")"
  curl -sS -c "$cj" -b "$cj" -o /dev/null --data-urlencode "username=$1" --data-urlencode "password=${HORUS_DEMO_PASSWORD:-ops-demo-1}" \
    --data-urlencode "_csrf=$x" "$rules_base/login"
  curl -sS -c "$cj" -b "$cj" -o /dev/null "$rules_base/bpm/cockpit/"   # this page hands out the CSRF cookie of the signed-in session
  me="$(curl -sS -b "$cj" "$rules_base/api/bpm/me" | jq -r '.user.id // empty')"
  [[ "$me" == "$1" ]] || die "$1 did not sign in to the engine cockpit (got '${me:-nobody}'). Needs the dev profile and HORUS_DEMO_PASSWORD."
}
rules() { # user method path-after-the-rule-set [curl args] -> body; sets $http. Never paced: it does not go through the edge
  local nopace=1 u="$1" m="$2" pth="$3"; shift 3
  call -X "$m" -b "$work/rj-$u" -H "X-XSRF-TOKEN: $(awk '$6=="XSRF-TOKEN"{print $7}' "$work/rj-$u")" -H "Idempotency-Key: at23-$run-$RANDOM" "$@" "$rules_api$pth"
}
rules_publish() { # draft-version-json -> 0 once that version is PUBLISHED: maker requests, a different user, checker, approves
  local v lv h
  v="$(jq -r .version <<<"$1")"; lv="$(jq -r .lockVersion <<<"$1")"; h="$(jq -r .canonicalHash <<<"$1")"
  [[ "$v" =~ ^[0-9]+$ ]] || { say "      no draft to publish: $1" >&2; return 1; }
  rules maker POST "/versions/$v:request-publish" -H "If-Match: \"$lv\"" >/dev/null
  [[ "$http" == 200 ]] || { say "      request-publish of version $v answered http $http: $body" >&2; return 1; }
  lv="$(jq -r .lockVersion <<<"$body")"
  rules checker POST "/versions/$v:approve" -H "If-Match: \"$lv\"" -H 'Content-Type: application/json' \
    -d "{\"expectedCanonicalHash\":\"$h\",\"acknowledgedWarnings\":[]}" >/dev/null
  [[ "$http" == 200 && "$(jq -r .status <<<"$body")" == PUBLISHED ]] || { say "      approval of version $v answered http $http: $body" >&2; return 1; }
}
rule_version_of() { # paymentId -> the pay-limits version the payment was decided with, read from the process's own case table
  docker compose -f "$demo_root/deploy/compose.yml" exec -T postgres psql -U postgres -d payment_process -tAc \
    "select limit_rule_version from payment_process.prc_payment_case where payment_id = '$1'" 2>&1 | tr -d '[:space:]'
}
rules_in_force() { rules maker GET "" >/dev/null; jq -r '.publishedVersion // empty' <<<"$body"; }
cc_orig=""; cc_orig_hash=""
restore_rules() { # puts back, byte for byte, the version that was in force before the scene (a copy of it, so the same canonical hash)
  [[ -n "$cc_orig" ]] || return 0
  [[ -f "$work/rj-maker" && -f "$work/rj-checker" ]] || return 1
  local now h
  now="$(rules_in_force)"
  if [[ "$now" != "$cc_orig" ]]; then
    rules maker POST "/versions?copyOf=$cc_orig" >/dev/null
    [[ "$http" == 201 ]] || { printf 'FAIL: the original pay-limits could not be restored (copy of version %s answered http %s: %s)\n' "$cc_orig" "$http" "$body" >&2; return 1; }
    rules_publish "$body" || { printf 'FAIL: the restored pay-limits copy of version %s was not published\n' "$cc_orig" >&2; return 1; }
  fi
  rules maker GET "/versions/$(rules_in_force)" >/dev/null; h="$(jq -r .canonicalHash <<<"$body")"
  [[ "$h" == "$cc_orig_hash" ]] || { printf 'FAIL: the pay-limits in force differ from the original (hash %s, was %s)\n' "$h" "$cc_orig_hash" >&2; return 1; }
}
scene_config_change() {
  step "Scene config-change (AT-23): a payment type's limit is changed in the rule set, at run time, by two people"
  begin_scene
  hub_reset
  rules_signin maker; rules_signin checker
  local id s1 s2 s3 now draft before_tree after_tree newv edit="$work/pay-limits-edit.json"
  # The build of the stack may leave its own tracked files changed (a tsbuildinfo), so the scene compares the tree before and after.
  before_tree="$(git -C "$demo_root" diff 2>/dev/null | cksum)"
  cc_orig="$(rules_in_force)"; [[ -n "$cc_orig" ]] || die "pay-limits has no published version"
  rules maker GET "/versions/$cc_orig" >/dev/null; cc_orig_hash="$(jq -r .canonicalHash <<<"$body")"
  rules maker GET "/versions/$cc_orig/export?format=json" >/dev/null
  # One type, one rule: the daily limit of SG_FAST (rule LIM-FAST-PRESTIGE, the one that applies to Satish, a PRESTIGE customer; it also limits
  # SG_FAST_ACCOUNT) goes from the seeded S$200,000 to S$10, and its message changes with it. A rule set says money as "<amount> SGD", in dollars.
  # Only the daily limit changes: the per-payment cap stays at its seeded value, so the refusal is the daily one (LIMIT_EXCEEDED, with the new
  # S$10 in its words). Lowering the per-payment cap too would be refused first, as PER_PAYMENT_LIMIT_EXCEEDED (#564, #595).
  jq '(.rules[] | select(.id == "LIM-FAST-PRESTIGE") | .then) |= (.dailyLimit = "10.00 SGD" | .reasonMessage = "'"'"'Within the prestige FAST limit of S$10 a day.'"'"'")' <<<"$body" > "$edit"
  jq -e '.rules[] | select(.id == "LIM-FAST-PRESTIGE")' "$edit" >/dev/null || die "pay-limits version $cc_orig has no rule LIM-FAST-PRESTIGE"
  demo_cleanup_hooks="$demo_cleanup_hooks restore_rules"
  say "      pay-limits version $cc_orig is in force (hash ${cc_orig_hash:0:12}). Nothing in the repository, the jars or the images is touched in this scene."

  id="$(pay_dbs "pp-$run-cc1" $((4000 + c1)))"; [[ -n "$id" ]] || die "the first payment was not accepted (http $http $body)"
  s1="$(finish "$id")"
  expect "before the change: S\$$(( (4000 + c1) / 100 )).$(( (4000 + c1) % 100 )) goes through" "$(brief "$s1")" COMPLETED "$id, decided with pay-limits version $(rule_version_of "$id")"

  rules maker POST "/versions" -H 'Content-Type: application/yaml' --data-binary "@$edit" >/dev/null
  draft="$body"; newv="$(jq -r '.version // empty' <<<"$draft")"
  expect "maker imports the changed rule set as a draft (limit S\$10 a day, new wording)" "$http" 201 "version ${newv:-none}, created by $(jq -r '.createdBy // empty' <<<"$draft")"
  rules_publish "$draft" || die "pay-limits version $newv was not published"
  expect "checker approves what maker requested: the new version is in force" "$(rules_in_force)" "$newv" "requested by $(jq -r .requestedBy <<<"$body"), approved by $(jq -r .approvedBy <<<"$body"); no build, no restart"

  id="$(pay_dbs "pp-$run-cc2" $((4100 + c1)))"; [[ -n "$id" ]] || die "the second payment was not accepted (http $http $body)"
  s2="$(finish "$id")"
  expect "the next payment follows the new version: refused LIMIT_EXCEEDED" "$(brief "$s2")" "REJECTED LIMIT_EXCEEDED" "$id $(jq -c '{status,reasonCode}' <<<"$s2")"
  expect "the refused payment was decided with the new version" "$(rule_version_of "$id")" "$newv" "pay-limits version $newv"
  expect_re "the customer reads the refusal in words" "$(jq -r '.reasonMessage // ""' <<<"$s2")" '.' "$(jq -r '.reasonMessage // ""' <<<"$s2")"

  restore_rules; expect "the original pay-limits is back in force, same content hash (a copy of version $cc_orig)" "$?" 0 "now version $(rules_in_force), hash ${cc_orig_hash:0:12}"
  demo_cleanup_hooks="${demo_cleanup_hooks// restore_rules/}"; cc_orig=""
  id="$(pay_dbs "pp-$run-cc3" $((4200 + c1)))"; [[ -n "$id" ]] || die "the payment after the restore was not accepted (http $http $body)"
  s3="$(finish "$id")"
  expect "after the restore the same kind of payment goes through again" "$(brief "$s3")" COMPLETED "$id, decided with pay-limits version $(rule_version_of "$id")"
  after_tree="$(git -C "$demo_root" diff 2>/dev/null | cksum)"
  expect "the git tree is the same after the scene as before it" "$after_tree" "$before_tree" "git diff is byte for byte unchanged"
}

run_scene() {
  case "$1" in
    no-answer) scene_no_answer ;;
    hub-reject) scene_hub_reject ;;
    return-after-settle) scene_return_after_settle ;;
    inbound-credit) scene_inbound_credit ;;
    edda-request) scene_edda_request ;;
    fx-expiry) scene_fx_expiry ;;
    config-change) scene_config_change ;;
    *) die "unknown scene '$1'. Scenes: $scenes" ;;
  esac
}

# ---- the suite ---
# Order matters. demo-m6 moves the hub's clock forward for good, and after that demo-m3's bill payments fail, so m6 runs last.
# demo-m5 resolves the seed repair case once, so a second run needs `suite --fresh` (a full reset).-------------------------------------------------------------------------------------------------------
suite() {
  local s rc results="" failed=0
  [[ "${1:-}" == --fresh ]] && stack_reset
  for s in demo-m3 demo-m4 demo-m5 demo-m6; do
    step "Suite: tools/$s.sh"
    "$demo_root/tools/$s.sh"; rc=$?
    results="$results$(printf '\n  %-10s %s' "$s" "$([[ $rc == 0 ]] && echo PASS || echo "FAIL (exit $rc)")")"
    (( rc == 0 )) || failed=$((failed + 1))
  done
  printf '\n== Suite summary%s\n' "$results"
  if (( failed == 0 )); then echo "SUITE RESULT: PASS"; return 0; fi
  echo "SUITE RESULT: FAIL ($failed of 4)"; return 1
}

# ---- main ---------------------------------------------------------------------------------------------------------------
cmd="${1:-}"; shift 2>/dev/null || true
case "$cmd" in
  up) stack_up; demo_finish ;;
  reset) stack_reset; demo_finish ;;
  check) check_ready; demo_finish ;;
  hub-reset) open_session; hub_reset; ok "the hub forgot its orders, scripts, windows and mandates" "payments data untouched"; demo_finish ;;
  scene)
    name="${1:-}"; [[ -n "$name" ]] || usage
    case "$name" in
      list) printf '%s\n' $scenes; exit 0 ;;
      all) open_session; hub_reset; for s in $scenes; do run_scene "$s"; done ;;
      *) run_scene "$name" ;;
    esac
    demo_finish ;;
  suite) suite "$@"; exit $? ;;
  full)
    stack_reset
    for s in $scenes; do run_scene "$s"; done
    printf '\n== Scenes: %s checks, %s PASS, %s FAIL\n' "$nchecks" "$pass" "$fail"
    suite; src=$?
    (( fail == 0 && src == 0 )) && { echo "RESULT: PASS"; exit 0; }
    echo "RESULT: FAIL"; exit 1 ;;
  *) usage ;;
esac
