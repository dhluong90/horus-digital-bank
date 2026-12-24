#!/usr/bin/env bash
# Milestone 2 of the payments goal (#309): every payment control of M2, shown end to end on a fresh stack through the real
# edge and the payments BFF (the customer side) and the payments operator API (the bank side). One PASS or FAIL line per check.
#
#   1  repeat-payment warning (#303, #482, #488): warned, then confirmed or declined
#   2  bank caps with four-eyes (#299, #481): the channel cap and the ALL cap both apply, the stricter wins
#   3  customer lower limits (#300, #484): a lower limit refuses a payment; a raise waits and the old limit holds
#   4  call-back hold (#304, #486): held, released by an operator; held, cancelled by expiry
#   5  screening (#305, #487): a true hit is blocked, a possible hit waits for review
#   6  kill switch and operator block (#305, #487): maker-checker, then a payment type is refused
#   7  new-device cooling-off (#302, #483): the flag is switched on only here, from the profile with --emit-env
#
# Usage:  tools/demo-m2.sh            fresh stack (docker compose down -v, build, up), run, leave the stack running
#         M2_DOWN=1 tools/demo-m2.sh  bring the stack down when finished
#         M2_REUSE=1 tools/demo-m2.sh reuse a running stack (development only; limits lowered by an earlier run stay lowered)
# Needs Docker with Compose v2 (its bind mounts must be able to see this folder), JDK 25, Maven, Node 22, curl, jq, openssl, python3.
# The operator calls go to the payments port, which the demo publishes on 127.0.0.1:8082 only (an override file in a temp folder);
# no customer client can reach it. The operators sign in as op-maker and op-checker with the authorisation code and PKCE flow.
#
# What the script changes and how the exit puts it back (also when a check fails or the script stops part way):
#   bank caps SG_FAST (ALL, WEB, MOBILE)  no cap is in force before the run; the exit raises each one to S$500,000.00 per payment by a
#                                         new maker-checker change, as demo-m3 does (raised, not removed: a cap cannot be deleted)
#   kill switch of SG_FAST_ACCOUNT        switched on again by maker and checker (a change that was proposed and not approved changes nothing)
#   operator block of Satish              lifted by op-checker
#   Satish's own SG_FAST limit (S$30.00)  NOT instantly restorable: a raise waits 24 hours by design (D-104) and the script does not
#                                         bypass that. The exit asks for the raise back to the earlier value (with step-up), so the old
#                                         limit applies again a day later, and says so. Until then run `make demo-reset` before
#                                         tools/demo-step-up.sh, or that script ends "FAIL: no step-up challenge" (the S$1,000.00 is refused).
# A restore that fails (cap, kill switch or block still in force) is printed as WARNING with the answer of the failed call, and makes a
# run whose checks all passed exit 1. The own limit waiting for its 24 hours does not fail the run: it is by design and is printed as NEXT.
# D1 to D5 of the first run (#309) are fixed on main (#494, #495); the checks that found them stay as plain checks.
# Section 3 runs after section 6: a customer who lowers an own limit cannot raise it for 24 hours, so it would refuse every later payment.
set -uo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"; cd "$root"
edge="${EDGE_URL:-http://localhost:8080}"
kcurl="${KEYCLOAK_URL:-http://localhost:8180}"
kc="$kcurl/realms/horus-bank/protocol/openid-connect"
payments="${PAYMENTS_URL:-http://127.0.0.1:8082}"
code="${IAM_STEP_UP_SIMULATED_CODE:-246810}"
work="$(mktemp -d)"; jar="$work/jar"
pass=0; fail=0; run="$(date +%s)"
ovr="$work/ports.yml"
cat > "$ovr" <<'E'
services:
  payments:
    ports: ["127.0.0.1:8082:8082"]
E
files=(-f deploy/compose.yml -f "$ovr")
dc() { docker compose "${files[@]}" "$@"; }
# The script rewrites deploy/.env (profile, then cooling-off on in section 7): keep the file as it was and put it back on exit.
envf=deploy/.env; envsaved=0; flagged=0
if [[ -f "$envf" ]]; then cp "$envf" "$work/env.orig"; envsaved=1; fi
# State the exit has to undo. Each flag is set before the change is made and cleared when the script has put it back itself.
caps_changed=0; ks_off=0; blk_open=""; lim_lowered=0; lim_before=""; restore_failed=0
rwarn() { restore_failed=1; say "      WARNING: $*"; }
restore_controls() {
  [[ "$caps_changed$ks_off$lim_lowered" == 000 && -z "$blk_open" ]] && return 0
  say ""; say "== Putting back what this run changed"
  tokens >/dev/null 2>&1; signin >/dev/null 2>&1
  local ch c k et ph
  if [[ "$caps_changed" == 1 ]]; then
    for ch in ALL WEB MOBILE; do
      op "$capmaker" POST /api/v1/bank-limit-changes "{\"limitType\":\"SG_FAST\"$([[ $ch != ALL ]] && printf ',"channel":"%s"' "$ch"),\"dailyLimit\":$(money 100000000),\"perPaymentLimit\":$(money 50000000),\"reason\":\"M2 demo: restore $ch\"}" >/dev/null
      c="$(jq -r '.changeId // empty' <<<"$body")"; ph="$http"
      if [[ -z "$c" ]]; then rwarn "cap $ch was not put back: the proposal answered http $ph $body"; continue; fi
      et="$(etag "$capchecker" "/api/v1/bank-limit-changes/$c")"
      op "$capchecker" POST "/api/v1/bank-limit-changes/$c:approve" '' -H "If-Match: $et" >/dev/null
      if [[ "$http" == 200 ]]; then say "      cap $ch: raised again (change $c)"; else rwarn "cap $ch was not put back: the approval of $c answered http $http $body"; fi
    done
  fi
  if [[ "$ks_off" == 1 ]]; then
    op "$capmaker" POST /api/v1/kill-switch-changes '{"paymentType":"SG_FAST_ACCOUNT","killSwitch":false,"reason":"M2 demo: back on"}' >/dev/null
    k="$(jq -r '.changeId // empty' <<<"$body")"; ph="$http"
    if [[ -z "$k" ]]; then rwarn "the kill switch is still on: the proposal answered http $ph $body"
    else
      et="$(etag "$capchecker" "/api/v1/kill-switch-changes/$k")"
      op "$capchecker" POST "/api/v1/kill-switch-changes/$k:approve" '' -H "If-Match: $et" >/dev/null
      if [[ "$http" == 200 ]]; then say "      kill switch SG_FAST_ACCOUNT: back on"; else rwarn "the kill switch is still on: the approval of $k answered http $http $body"; fi
    fi
  fi
  if [[ -n "$blk_open" ]]; then
    et="$(etag "$capchecker" "/api/v1/payment-blocks/$blk_open")"
    op "$capchecker" POST "/api/v1/payment-blocks/$blk_open:lift" '{"reason":"M2 demo: lifted"}' -H "If-Match: $et" >/dev/null
    if [[ "$http" == 200 ]]; then say "      block of Satish: lifted"; else rwarn "the block of Satish is still in force: the lift answered http $http $body"; fi
  fi
  if [[ "$lim_lowered" == 1 && -n "$lim_before" && "$lim_before" != null ]]; then
    local tok; tok="$(stepup CUSTOMER_LIMIT_RAISE "{\"limitType\":\"SG_FAST\",\"currency\":\"SGD\",\"amountMinor\":\"$lim_before\"}")"
    api -H "Idempotency-Key: m2-$run-restore" -d "{\"limit\":$(money "$lim_before"),\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/limits/SG_FAST:set" >/dev/null
    if [[ "$http" == 200 ]]; then
      say "      Satish's own SG_FAST limit is still S\$30.00: the raise back to minor units $lim_before was accepted and takes effect at $(jq -r '.pendingEffectiveAt // "?"' <<<"$body") (24 hours, by design)."
    else
      say "      WARNING: Satish's own SG_FAST limit is S\$30.00 and the raise back to minor units $lim_before was refused: http $http $body"
    fi
    say "      NEXT: a payment above S\$30.00 is refused until then. Run 'make demo-reset' before tools/demo-step-up.sh."
  elif [[ "$lim_lowered" == 1 ]]; then
    say "      NEXT: Satish's own SG_FAST limit is still S\$30.00 (the earlier value was not read). Run 'make demo-reset' before tools/demo-step-up.sh."
  fi
}
cleanup() {
  local rc=$?
  [[ "${M2_DOWN:-0}" != 1 ]] && restore_controls
  [[ "${M2_DOWN:-0}" == 1 ]] && dc down -v >/dev/null 2>&1
  if [[ "$envsaved" == 1 ]]; then cp "$work/env.orig" "$envf"; else rm -f "$envf"; fi
  # Section 7 restarted payment-process with the cooling-off on; put the running stack back too, or the next demo script (proxy-qr) is refused.
  [[ "$flagged" == 1 && "${M2_DOWN:-0}" != 1 ]] && dc up -d --force-recreate --wait payment-process >/dev/null 2>&1
  rm -rf "$work"
  # Checks that all passed but a control left changed is still a failed run.
  [[ "$rc" == 0 && "$restore_failed" == 1 ]] && exit 1
  return 0
}
trap cleanup EXIT

# Test hook for the restore (#555): M2_FORCE_FAIL_AT=ks-off|block-open|limit-lowered stops the run there with exit 7, as a failure would.
force() { [[ "${M2_FORCE_FAIL_AT:-}" == "$1" ]] && { printf 'FAIL: forced stop at %s (M2_FORCE_FAIL_AT)\n' "$1"; exit 7; }; return 0; }
say() { printf '%s\n' "$*"; }
step() { printf '\n== %s\n' "$*"; }
ok() { pass=$((pass + 1)); printf 'PASS: %s\n      %s\n' "$1" "${2:-}"; }
bad() { fail=$((fail + 1)); printf 'FAIL: %s\n      %s\n' "$1" "${2:-}"; }
expect() { # label actual expected evidence
  if [[ "$2" == "$3" ]]; then ok "$1" "${4:-$2}"; else bad "$1" "expected '$3', got '$2'. ${4:-}"; fi
}

# The edge allows a few sign-ins, payments and step-up submissions a minute (429): wait and repeat.
call() { # curl args -> body; sets $http
  local out i
  for i in 1 2 3 4 5 6; do
    out="$(curl -sS -w '\n%{http_code}' "$@")"; http="${out##*$'\n'}"; body="${out%$'\n'*}"
    [[ "$http" == 429 ]] || break
    sleep 15
  done
  printf '%s' "$body"
}
api() { call -b "$jar" -H 'Content-Type: application/json' "$@"; }
signin() { call -c "$jar" -o /dev/null -H 'Content-Type: application/json' -d "{\"username\":\"${1:-satish}\",\"password\":\"${2:-Satish-demo-1}\"}" "$edge/v1/sessions" >/dev/null; }

# ---- the customer side -----------------------------------------------------------------------------------------------
pay() { # key amountMinor accountNumber bankCode name [payeeId] -> paymentId (repeats with the same key when the BFF is not ready)
  local payee="" i out; [[ -n "${6:-}" ]] && payee=",\"payeeId\":\"$6\""
  for i in 1 2 3 4 5 6; do
    out="$(api -H "Idempotency-Key: $1" -d "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"$from\"$payee,\"amount\":{\"currency\":\"SGD\",\"amountMinor\":$2},\
\"creditorAccount\":{\"accountNumber\":\"$3\",\"bankCode\":\"$4\",\"name\":\"$5\"},\"reference\":\"M2 demo\"}" "$edge/v1/payments")"
    [[ "$(jq -r '.paymentId // empty' <<<"$out" 2>/dev/null)" ]] && { jq -r .paymentId <<<"$out"; return; }
    sleep 5
  done
  printf 'create payment %s: http %s %s\n' "$1" "$http" "$out" >&2
}
pay_dbs() { pay "$1" "$2" "${3:-0123456789}" DBSSSGSG "${4:-Lim Mei Ling}"; }
pay_own() { pay "$1" "$2" 100-300001-5 HORUSSGSG "Rohan Nair" pye_01JD0000000000000000000001; }
status() { api "$edge/v1/payments/$1"; }
waitfor() { # paymentId seconds jq-condition -> the status that met it (or the last one)
  local s i
  for i in $(seq 1 "$2"); do
    s="$(status "$1")"; jq -e "(.paymentId != null) and ($3)" >/dev/null 2>&1 <<<"$s" && { printf '%s' "$s"; return 0; }; sleep 1
  done
  printf '%s' "$s"; return 1
}
settled() { waitfor "$1" "${2:-40}" '.status != "PENDING" or .hold != null'; }      # past PENDING: final, waiting for the customer, or held
# Scam scoring adds points for payments in the last 24 hours, so later payments of this run may be held for a call-back whatever
# their payee. "Accepted" therefore means: past every refusal of the control under test.
ACCEPTED='.status == "PENDING_AUTH" or .status == "COMPLETED" or .hold != null'
accepted() { jq -r "if ($ACCEPTED) then \"ACCEPTED\" else \"\(.status) \(.reasonCode // \"\")\" end" <<<"$1"; }
brief() { jq -r '"\(.status)\(if .reasonCode then " " + .reasonCode else "" end)"' <<<"$1"; }
stepup() { # action binding-json -> stepUpToken (the demo verifier takes the demo code)
  local c t
  c="$(api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"action\":\"$1\",\"method\":\"PASSKEY\",\"binding\":$2}" "$edge/v1/payments/step-ups" | jq -r .challengeId)"
  t="$(api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"proof\":\"$code\"}" "$edge/v1/payments/step-ups/$c/verify" | jq -r .stepUpToken)"
  printf '%s' "$t"
}

finish() { # paymentId -> final status; signs with Face ID when the payment waits for the customer (scam scoring may ask for it)
  local s tok c
  s="$(settled "$1" 60)"
  if [[ "$(jq -r .status <<<"$s")" == PENDING_AUTH ]]; then
    c="$(api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"action\":\"PAYMENT_ORDER_SIGN\",\"method\":\"PASSKEY\",\"binding\":{\"paymentId\":\"$1\"}}" "$edge/v1/payments/step-ups" | jq -r .challengeId)"
    tok="$(api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"proof\":\"$code\"}" "$edge/v1/payments/step-ups/$c/verify" | jq -r .stepUpToken)"
    api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/$1/step-up" >/dev/null
    s="$(waitfor "$1" 60 '.status == "COMPLETED" or .status == "REJECTED"')"
  fi
  printf '%s' "$s"
}

# ---- the bank side ---------------------------------------------------------------------------------------------------
svc() { curl -sS -d grant_type=client_credentials -d "client_id=$1" -d "client_secret=$2" "$kc/token" | jq -r .access_token; }
optoken() { # user password -> access token (authorisation code with PKCE, headless)
  local v ch cj page action loc c
  v="$(openssl rand -base64 48 | tr -d '=+/\n' | cut -c1-64)"
  ch="$(printf %s "$v" | openssl dgst -sha256 -binary | openssl base64 -A | tr '+/' '-_' | tr -d '=')"
  cj="$work/op-cookies"; : > "$cj"
  page="$(curl -sS -c "$cj" -b "$cj" -G "$kc/auth" --data-urlencode client_id=payments-operator --data-urlencode response_type=code \
    --data-urlencode scope=openid --data-urlencode redirect_uri=http://localhost:8080/operator/cb --data-urlencode code_challenge="$ch" \
    --data-urlencode code_challenge_method=S256)"
  action="$(printf %s "$page" | grep -o 'action="[^"]*"' | head -1 | sed 's/action="//;s/"$//;s/&amp;/\&/g')"
  loc="$(curl -sS -c "$cj" -b "$cj" -o /dev/null -D - --data-urlencode "username=$1" --data-urlencode "password=$2" "$action" | tr -d '\r' | awk 'tolower($1)=="location:"{print $2}')"
  c="$(printf %s "$loc" | sed -n 's/.*[?&]code=\([^&]*\).*/\1/p')"
  curl -sS "$kc/token" -d grant_type=authorization_code -d client_id=payments-operator -d "code=$c" \
    -d redirect_uri=http://localhost:8080/operator/cb -d "code_verifier=$v" | jq -r '.access_token // empty'
}
claim() { python3 -c 'import sys,base64,json
p=sys.argv[1].split(".")[1]; p+="="*(-len(p)%4); d=json.loads(base64.urlsafe_b64decode(p))
for k in sys.argv[2].split("."): d=d.get(k) if isinstance(d,dict) else None
print(json.dumps(d))' "$1" "$2"; }
op() { # token method path [json] [extra curl args...] -> body; sets $http
  local t="$1" m="$2" p="$3" b="${4:-}"; shift 4 2>/dev/null || shift $#
  call -X "$m" -H "Authorization: Bearer $t" -H 'Content-Type: application/json' -H "Idempotency-Key: op-$run-$RANDOM" ${b:+-d "$b"} "$@" "$payments$p"
}
etag() { curl -sS -D - -o /dev/null -H "Authorization: Bearer $1" "$payments$2" | tr -d '\r' | awk 'tolower($1)=="etag:"{print $2}'; }
money() { printf '{"currency":"SGD","amountMinor":%s}' "$1"; }

tokens() { # access tokens last five minutes: fetch fresh ones before each section
  maker="$(optoken op-maker "${OPERATOR_MAKER_PASSWORD:-Maker-demo-1}")"; checker="$(optoken op-checker "${OPERATOR_CHECKER_PASSWORD:-Checker-demo-1}")"
  capmaker="$maker"; capchecker="$checker"
  svctok="$(svc payments-bff-svc "${PAYMENTS_BFF_SVC_SECRET:-horus-payments-bff-svc-demo}")"
}

# ---------------------------------------------------------------------------------------------------------------------
step "0. Fresh stack"
if [[ "${M2_REUSE:-0}" != 1 ]]; then
  # The profile drives the runtime (D-103). The cooling-off flag is held back until check 7: with no device claim on the token the
  # check fails closed and would refuse every payment to a new payee, so it is switched on only for that check.
  tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml > deploy/.env || { say "FAIL: profile did not validate"; exit 1; }
  sed -i.bak 's/^NEW_DEVICE_COOLING_OFF_ENABLED=.*/NEW_DEVICE_COOLING_OFF_ENABLED=false/' deploy/.env && rm -f deploy/.env.bak
  dc down -v >/dev/null 2>&1
  make jars web >/dev/null 2>&1 || { say "FAIL: build"; exit 1; }
  dc up -d --build --wait --wait-timeout 400 >/dev/null 2>&1 || { dc ps; say "FAIL: the stack did not become healthy"; exit 1; }
fi
dc ps --format '{{.Name}} {{.Status}}' | awk '{print "      " $0}'
signin
from="$(api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Everyday") | .accountId')"
to="$(api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Savings") | .accountId')"
[[ -n "$from" && -n "$to" ]] || { say "FAIL: Satish's accounts not found"; exit 1; }
ok "stack healthy, Satish signed in through the edge" "Everyday $from, Savings $to"

# D1 (fixed, #494): payment-process reaches the screening adapter. A payment to Rohan, a saved payee at this bank, needs no step-up.
id="$(pay_own "m2-$run-pre" 100)"; s="$(settled "$id" 40)"
expect "S\$1.00 to a saved payee reaches the end (screening reachable)" "$(brief "$s")" COMPLETED "$id"
# D4 (fixed, #495, D-110): a move between my own accounts is not screened by name; the exemption leaves an immutable audit row.
id="$(api -H "Idempotency-Key: m2-$run-own" -d "{\"type\":\"OWN_TRANSFER\",\"fromAccountId\":\"$from\",\"toAccountId\":\"$to\",\"amount\":$(money 100),\"reference\":\"M2 own\"}" "$edge/v1/payments" | jq -r .paymentId)"
s="$(settled "$id" 40)"
expect "own transfer S\$1.00 between my two accounts" "$(brief "$s")" COMPLETED "$id"
pgq() { docker exec "$(dc ps -q postgres)" psql -U postgres -d payments -tAc "$1" 2>&1; }
expect "the own-account transfer left an EXEMPT_OWN_ACCOUNT audit row (D-110)" "$(pgq "select screening || ' ' || rule_id || ' ' || own_account_products from payments.pay_screening_exemption where payment_id='$id'")" "EXEMPT_OWN_ACCOUNT SCR-OWN-ACCOUNT-EXEMPT EVERYDAY,SAVINGS" "$id"
expect "the exemption row cannot be changed (append-only)" "$(pgq "update payments.pay_screening_exemption set actor='x' where payment_id='$id'" | grep -c 'append-only')" 1
expect "the payment to the saved payee left no exemption row" "$(pgq "select count(*) from payments.pay_screening_exemption where payment_id <> '$id'")" 0 "only the own-account move is exempt"

# D2 (fixed, #494): an operator token carries the operator role. D3 (fixed, #494): the operator users use the bank-caps API.
tokens
[[ -n "$maker" && -n "$checker" ]] || { say "FAIL: operator sign-in did not return a token"; exit 1; }
roles="$(claim "$maker" realm_access.roles)"
# op-maker holds the operator role and the maker role (D-124): the API needs both.
roles="$(jq -c 'sort' <<<"$roles")"
expect "operator token carries the roles payments-operator and payments-ops-maker" "$roles" '["payments-operator","payments-ops-maker"]'
op "$maker" GET /api/v1/bank-limit-caps '' >/dev/null
expect "operator user op-maker can use the bank-caps API" "$http" 200 "GET /api/v1/bank-limit-caps"

# ---------------------------------------------------------------------------------------------------------------------
step "1. Repeat-payment warning (#303, #482, #488)"
# A saved own-bank payee: the repeats run to the end (the customer signs when scoring asks for it).
id1="$(pay_own "m2-$run-dup1" 4321)"; s="$(finish "$id1")"
expect "the first S\$43.21 to Rohan is sent" "$(brief "$s")" COMPLETED "$id1"
id2="$(pay_own "m2-$run-dup2" 4321)"; s="$(waitfor "$id2" 40 '.duplicate != null')"
expect "the same payment again is warned, not sent" "$(jq -r '"\(.status) earlier=\(.duplicate.earlier.amount.amountMinor) \(.duplicate.earlier.payeeNameMasked)"' <<<"$s")" "PENDING earlier=4321 Rohan N***" "$id2 shows only the customer's own earlier payment, masked"
api -H "Idempotency-Key: m2-$run-ans1" -d '{"confirmed":true}' "$edge/v1/payments/$id2/duplicate-answer" >/dev/null
expect "answering 'send again' is delivered" "$http" 202
s="$(finish "$id2")"; expect "confirmed: the repeat is sent" "$(brief "$s")" COMPLETED "$id2"
id3="$(pay_own "m2-$run-dup3" 4321)"; s="$(waitfor "$id3" 40 '.duplicate != null')"
api -H "Idempotency-Key: m2-$run-ans2" -d '{"confirmed":false}' "$edge/v1/payments/$id3/duplicate-answer" >/dev/null
expect "answering 'don't send' is delivered" "$http" 202
s="$(settled "$id3" 60)"; expect "declined: the repeat ends, nothing sent" "$(brief "$s")" "REJECTED DUPLICATE_DECLINED" "$id3"
api -H "Idempotency-Key: m2-$run-ans3" -d '{"confirmed":true}' "$edge/v1/payments/$id3/duplicate-answer" >/dev/null
expect "an answer to a payment that is no longer waiting is refused" "$http $(jq -r .code <<<"$body")" "409 PAYMENT_NOT_WAITING"
signin rohan "${DEMO_USER2_PASSWORD:-Rohan-demo-1}"
api "$edge/v1/payments/$id2" >/dev/null
expect "another customer cannot read the repeat" "$http" 404 "same as an unknown id"
signin

# ---------------------------------------------------------------------------------------------------------------------
tokens
step "2. Bank caps by channel, four-eyes (#299, #481, D-108): the stricter cap wins"
propose() { # channel daily perPayment -> changeId
  local ch=""; [[ "$1" != ALL ]] && ch=",\"channel\":\"$1\""
  op "$capmaker" POST /api/v1/bank-limit-changes "{\"limitType\":\"SG_FAST\"$ch,\"dailyLimit\":$(money "$2"),\"perPaymentLimit\":$(money "$3"),\"reason\":\"M2 demo $1\"}" | jq -r '.changeId // empty'
}
decide() { # changeId -> http of the approval by the second person
  local et; et="$(etag "$capchecker" "/api/v1/bank-limit-changes/$1")"
  op "$capchecker" POST "/api/v1/bank-limit-changes/$1:approve" '' -H "If-Match: $et" >/dev/null; echo "$http"
}
caps_changed=1
c_all="$(propose ALL 100000 50000)"; c_web="$(propose WEB 100000 20000)"; c_mob="$(propose MOBILE 100000 10000)"
[[ -n "$c_all$c_web$c_mob" ]] || bad "three cap proposals" "no change ids; last answer $http"
et="$(etag "$capmaker" "/api/v1/bank-limit-changes/$c_web")"
op "$capmaker" POST "/api/v1/bank-limit-changes/$c_web:approve" '' -H "If-Match: $et" >/dev/null
expect "the proposer cannot approve their own cap" "$http $(jq -r .code <<<"$body")" "422 FOUR_EYES_REQUIRED" "nothing applies until a second person approves"
op "$capchecker" GET /api/v1/bank-limit-caps '' >/dev/null
expect "no cap in force before approval" "$(jq -r '.data // [] | length' <<<"$body")" 0 "GET /api/v1/bank-limit-caps"
for c in "$c_all" "$c_web" "$c_mob"; do [[ "$(decide "$c")" == 200 ]] || bad "approve $c" "http $http $body"; done
op "$capchecker" GET /api/v1/bank-limit-caps '' >/dev/null
say "      caps in force: $(jq -c '[.data[] | {channel, daily: .dailyLimit.amountMinor, perPayment: .perPaymentLimit.amountMinor}]' <<<"$body")"
expect "three caps in force after the second person approved" "$(jq -r '.data | length' <<<"$body")" 3
# Satish signs in at the edge as the customer-bff client, which is the WEB channel. WEB per payment S$200.00, ALL S$500.00, MOBILE
# S$100.00: S$250.00 is over the stricter WEB cap; S$150.00 is under it although it is over the MOBILE cap.
resv() { docker exec "$(dc ps -q postgres)" psql -U postgres -d payments -tAc "select limit_type from payments.pay_limit_reservation where payment_id='$1'" 2>/dev/null; }
id="$(pay_dbs "m2-$run-cap1" 25000)"; s="$(settled "$id" 40)"
if [[ "$(brief "$s")" == "REJECTED PER_PAYMENT_LIMIT_EXCEEDED" ]]; then ok "S\$250.00 to another bank on the web is refused by the WEB cap on SG_FAST" "$id"
else bad "S\$250.00 to another bank on the web is refused by the WEB cap on SG_FAST" "$id $(accepted "$s"); reserved under limit type $(resv "$id")"; fi
id="$(pay_dbs "m2-$run-cap3" 15000)"; s="$(settled "$id" 40)"
expect "S\$150.00 passes: the MOBILE S\$100.00 cap does not apply to the web" "$(accepted "$s")" ACCEPTED "$id $(jq -c '{status, hold: (.hold != null)}' <<<"$s")"
tokens
step "4. Call-back hold (#304, #486, D-105)"
mule=8888000001   # on the mule list of the fraud mock: the payee scores 100
holdpay() { pay_dbs "$1" "$2" "$mule" "Lim Mei Ling"; }
h1="$(holdpay "m2-$run-h1" 2500)"; s="$(waitfor "$h1" 60 '.hold != null')"
expect "a payment to a mule-listed account is held for a call-back" "$(jq -r '"\(.status) hold=\(.hold != null)"' <<<"$s")" "PENDING hold=true" "$(jq -c '{hold, reasonCode}' <<<"$s")"
leak="$(jq -r 'tostring | test("scam|fraud|risk|score|suspicious|mule"; "i")' <<<"$s")"
expect "the customer read names no reason, score or signal" "$leak" false
op "$maker" GET "/api/v1/callback-holds/$h1" '' >/dev/null
say "      operator read: $(jq -c '{status, score, signals}' <<<"$body")"
expect "the operator sees the hold with its score" "$http $(jq -r .status <<<"$body")" "200 HELD"
op "$maker" POST "/api/v1/callback-holds/$h1:release" '{"reason":"Called the customer, confirmed"}' >/dev/null
expect "the operator releases the hold" "$http $(jq -r .status <<<"$body")" "200 RELEASED"
s="$(waitfor "$h1" 60 '.hold == null and .status != "PENDING"')"
expect "after release the payment carries on past the hold" "$(accepted "$s" | sed 's/ACCEPTED/CARRIED/')" CARRIED "$h1 $(jq -r .status <<<"$s")"
op "$maker" GET /api/v1/payment-control-audits '' >/dev/null
# expiry: the clock is the database's. The hold is moved into the past (the 24 h expiry is a profile value, minimum one hour).
h2="$(holdpay "m2-$run-h2" 2600)"; s="$(waitfor "$h2" 60 '.hold != null')"
expect "a second payment is held" "$(jq -r '"\(.status) hold=\(.hold != null)"' <<<"$s")" "PENDING hold=true" "$h2"
docker exec "$(dc ps -q postgres)" psql -U postgres -d payments -q -c "update payments.pay_callback_hold set held_at = now() - interval '25 hours', call_back_by = now() - interval '21 hours', hold_expires_at = now() - interval '1 minute' where payment_id = '$h2' and status = 'HELD'" >/dev/null
say "      (demo only: the hold's clock was moved 25 hours back in the payments database)"
s="$(waitfor "$h2" 120 '.status != "PENDING"')"
expect "an unanswered hold is cancelled by expiry and the payment ends" "$(brief "$s")" "REJECTED HOLD_CANCELLED" "$h2"
op "$maker" GET "/api/v1/callback-holds/$h2" '' >/dev/null
expect "the hold shows EXPIRED, decided by the system" "$(jq -r '"\(.status) \(.decidedBy)"' <<<"$body")" "EXPIRED system:hold-expiry"
op "$maker" POST "/api/v1/callback-holds/$h2:release" '{}' >/dev/null
expect "a decision on an ended hold is refused" "$http $(jq -r .code <<<"$body")" "409 CALLBACK_HOLD_STATE_CONFLICT"
op "$svctok" GET /api/v1/callback-holds '' >/dev/null
expect "a service token cannot use the operator hold API" "$http" 403

# ---------------------------------------------------------------------------------------------------------------------
step "5. Screening (#305, #487)"
id="$(pay_dbs "m2-$run-scr1" 2000 0123456789 "SANCTIONS Test Trading")"; s="$(settled "$id" 40)"
expect "a true screening hit is refused" "$(brief "$s")" "REJECTED PAYMENT_DECLINED" "$id; the customer is not told why"
id="$(pay_dbs "m2-$run-scr2" 2000 0123456789 "POSSIBLE Match Holdings")"; sleep 12; s="$(status "$id")"
expect "a possible hit waits for review: not sent, not rejected" "$(jq -r .status <<<"$s")" PENDING "$id held for compliance review"

# ---------------------------------------------------------------------------------------------------------------------
tokens
step "6. Kill switch and operator block, maker-checker (#305, #487, D-101)"
# SG_FAST is the other name of the type: the switch must stop the orders the app sends as SG_FAST_ACCOUNT (#650).
op "$maker" POST /api/v1/kill-switch-changes '{"paymentType":"SG_FAST","killSwitch":true,"reason":"M2 demo: payment type off"}' >/dev/null
ks="$(jq -r '.changeId // empty' <<<"$body")"; expect "op-maker proposes switching SG_FAST_ACCOUNT off" "$http" 201 "$ks"
et="$(etag "$maker" "/api/v1/kill-switch-changes/$ks")"
op "$maker" POST "/api/v1/kill-switch-changes/$ks:approve" '' -H "If-Match: $et" >/dev/null
expect "the maker cannot approve their own change" "$http $(jq -r .code <<<"$body")" "422 FOUR_EYES_REQUIRED"
id="$(pay_dbs "m2-$run-ks0" 1501)"; s="$(settled "$id" 40)"
expect "nothing changes before the second person approves" "$(accepted "$s")" ACCEPTED "$id"
op "$checker" POST "/api/v1/kill-switch-changes/$ks:approve" '' -H "If-Match: $et" >/dev/null
[[ "$http" == 200 ]] && ks_off=1
expect "op-checker approves" "$http $(jq -r .status <<<"$body")" "200 APPROVED"
force ks-off
id="$(pay_dbs "m2-$run-ks1" 1502)"; s="$(settled "$id" 40)"
expect "a payment of the switched-off type is refused" "$(brief "$s")" "REJECTED PAYMENT_TYPE_SUSPENDED" "$id $(jq -r .reasonMessage <<<"$s")"
op "$maker" POST /api/v1/kill-switch-changes '{"paymentType":"SG_FAST_ACCOUNT","killSwitch":false,"reason":"M2 demo: back on"}' >/dev/null
ks2="$(jq -r '.changeId // empty' <<<"$body")"; et="$(etag "$checker" "/api/v1/kill-switch-changes/$ks2")"
op "$checker" POST "/api/v1/kill-switch-changes/$ks2:approve" '' -H "If-Match: $et" >/dev/null
[[ "$http" == 200 ]] && ks_off=0
expect "switching it back on needs the second person too" "$http $(jq -r .status <<<"$body")" "200 APPROVED"
id="$(pay_dbs "m2-$run-ks2" 1503)"; s="$(settled "$id" 40)"
expect "the type works again" "$(accepted "$s")" ACCEPTED "$id"
# Operator block of one customer.
op "$maker" POST /api/v1/payment-blocks '{"partyId":"C-1001","reason":"M2 demo: customer block","lapseAfterSeconds":3600}' >/dev/null
blk="$(jq -r '.blockId // empty' <<<"$body")"; expect "op-maker proposes a block of Satish" "$http" 201 "$blk"
op "$maker" GET "/api/v1/payment-blocks/$blk" '' >/dev/null; et="$(etag "$maker" "/api/v1/payment-blocks/$blk")"
op "$maker" POST "/api/v1/payment-blocks/$blk:approve" '' -H "If-Match: $et" >/dev/null
expect "the maker cannot approve their own block" "$http" 422 "$(jq -r .code <<<"$body")"
op "$checker" POST "/api/v1/payment-blocks/$blk:approve" '' -H "If-Match: $et" >/dev/null
[[ "$http" == 200 ]] && blk_open="$blk"
expect "op-checker approves the block" "$http" 200 "$(jq -r .status <<<"$body")"
force block-open
id="$(pay_dbs "m2-$run-blk1" 1504)"; s="$(settled "$id" 40)"
expect "a blocked customer's payment is refused" "$(brief "$s")" "REJECTED PAYMENT_DECLINED" "$id"
et="$(etag "$checker" "/api/v1/payment-blocks/$blk")"
op "$checker" POST "/api/v1/payment-blocks/$blk:lift" '{"reason":"M2 demo: lifted"}' -H "If-Match: $et" >/dev/null
[[ "$http" == 200 ]] && blk_open=""
expect "the block is lifted" "$http" 200 "$(jq -r .status <<<"$body")"
op "$checker" GET "/api/v1/payment-control-audits" '' >/dev/null
say "      audit kinds written: $(jq -r '[.data[]? | .controlKind] | unique | join(", ")' <<<"$body")"
expect "every control change is in the audit trail" "$(jq -r '[.data[]? | .controlKind] | (index("PAYMENT_TYPE_SWITCH") != null)' <<<"$body")" true

# ---------------------------------------------------------------------------------------------------------------------
step "3. Customer lower limits (#300, #484, D-104)"
api "$edge/v1/payments/limits" >/dev/null
say "      limits before: $(jq -c '[.limits[] | select(.limitType=="SG_FAST") | {limit: .limit.amountMinor, bankMaximum: .bankMaximum.amountMinor}]' <<<"$body")"
lim_before="$(api "$edge/v1/payments/limits" | jq -r '[.limits[] | select(.limitType=="SG_FAST")][0] | (.limit.amountMinor // .bankMaximum.amountMinor)')"
lim_lowered=1
api -H "Idempotency-Key: m2-$run-low" -d "{\"limit\":$(money 3000)}" "$edge/v1/payments/limits/SG_FAST:set" >/dev/null
expect "lowering my own FAST limit to S\$30.00 applies at once" "$http $(jq -r .limit.amountMinor <<<"$body")" "200 3000"
force limit-lowered
id="$(pay_dbs "m2-$run-low1" 4102)"; s="$(settled "$id" 40)"
if [[ "$(brief "$s")" == "REJECTED LIMIT_EXCEEDED" ]]; then ok "S\$41.00 to another bank is refused by my own S\$30.00 limit" "$id $(jq -c '.limit | {daily, usedToday, remaining}' <<<"$s")"
else bad "S\$41.00 to another bank is refused by my own S\$30.00 limit " "$id $(accepted "$s"); reserved under limit type $(resv "$id"), so the SG_FAST limit does not see it"; fi
api -H "Idempotency-Key: m2-$run-over" -d "{\"limit\":$(money 99999999)}" "$edge/v1/payments/limits/SG_FAST:set" >/dev/null
expect "a limit above the bank maximum is refused" "$http $(jq -r .code <<<"$body")" "422 LIMIT_ABOVE_BANK_MAXIMUM" "no step-up asked, nothing changed"
tok="$(stepup CUSTOMER_LIMIT_RAISE '{"limitType":"SG_FAST","currency":"SGD","amountMinor":"8000"}')"
api -H "Idempotency-Key: m2-$run-raise" -d "{\"limit\":$(money 8000),\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/limits/SG_FAST:set" >/dev/null
expect "a raise to S\$80.00 is accepted but waits" "$http $(jq -r '[.limit.amountMinor, .pendingLimit.amountMinor] | @csv' <<<"$body")" '200 3000,8000' "pendingEffectiveAt $(jq -r .pendingEffectiveAt <<<"$body")"
[[ "$(jq -r .pendingEffectiveAt <<<"$body")" > "$(date -u +%Y-%m-%dT%H:%M)" ]] && ok "the raise starts later than now (24 h wait)" "$(jq -r .pendingEffectiveAt <<<"$body")" || bad "the raise starts later than now" "$body"
id="$(pay_dbs "m2-$run-low2" 5003)"; s="$(settled "$id" 40)"
if [[ "$(brief "$s")" == "REJECTED LIMIT_EXCEEDED" ]]; then ok "S\$50.00 is still refused while the raise waits (old limit holds)" "$id"
else bad "S\$50.00 is still refused while the raise waits " "$id $(accepted "$s"); reserved under limit type $(resv "$id")"; fi
api -H "Idempotency-Key: m2-$run-cancel" -d '{}' "$edge/v1/payments/limits/SG_FAST:cancel-raise" >/dev/null
expect "cancelling the raise keeps the lower limit, no step-up" "$http $(jq -r '[.limit.amountMinor, (.pendingLimit // "none")] | @csv' <<<"$body")" '200 3000,"none"'

# ---------------------------------------------------------------------------------------------------------------------
# ---------------------------------------------------------------------------------------------------------------------
step "7. New-device cooling-off (#302, #483, D-104)"
say "      switching the flag on from the profile: tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml > deploy/.env"
tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml > deploy/.env || { say "FAIL: profile did not validate"; exit 1; }
flagged=1
dc up -d --wait payment-process >/dev/null 2>&1 || { say "FAIL: payment-process did not restart healthy"; exit 1; }
sleep 15; signin
id="$(pay_dbs "m2-$run-cool1" 5000)"; s="$(settled "$id" 40)"
expect "a payment to a new payee in the cooling-off is refused" "$(brief "$s")" "REJECTED COOLING_OFF_ACTIVE" "$id $(jq -r .reasonMessage <<<"$s")"
hrs="$(python3 -c 'import sys,datetime as d
o=d.datetime.fromisoformat(sys.argv[1].replace("Z","+00:00")); print(round((o-d.datetime.now(d.timezone.utc)).total_seconds()/3600))' "$(jq -r '.opensAt // "1970-01-01T00:00:00Z"' <<<"$s")")"
expect "it says when payments open again: about 12 hours from now (the regulatory floor)" "$hrs" 12 "opensAt $(jq -r .opensAt <<<"$s")"

# ---------------------------------------------------------------------------------------------------------------------
printf '\n== Result: %s PASS, %s FAIL\n' "$pass" "$fail"
[[ "$fail" == 0 ]]
