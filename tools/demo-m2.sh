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
# Two defects of main are detected by this script and then worked around, so the later checks can run. Each is a FAIL line:
#   D1  payment-process has no SCREENING_URL in deploy/compose.yml, so every payment ends REJECTED PAYMENT_DECLINED
#   D2  the realm has no `roles` client scope, so an operator token carries no realm_access and every operator call is 403
# Two more are only reported: D3 (the operator users cannot use the bank-caps API) and D4 (an own-account transfer is screened with no
# name and refused). D5 (the pay-limits rule set gets only the projected total, so every payment is reserved as INTERNAL_TRANSFER and the
# SG_FAST limits and caps never see a pay-anyone payment) is reported by the checks of sections 2 and 3.
set -uo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"; cd "$root"
edge="${EDGE_URL:-http://localhost:8080}"
kcurl="${KEYCLOAK_URL:-http://localhost:8180}"
kc="$kcurl/realms/horus-bank/protocol/openid-connect"
payments="${PAYMENTS_URL:-http://127.0.0.1:8082}"
code="${IAM_STEP_UP_SIMULATED_CODE:-246810}"
work="$(mktemp -d)"; jar="$work/jar"
pass=0; fail=0; run="$(date +%s)"
ovr="$work/ports.yml"; ovr2="$work/screening.yml"
cat > "$ovr" <<'E'
services:
  payments:
    ports: ["127.0.0.1:8082:8082"]
E
cat > "$ovr2" <<'E'
services:
  payment-process:
    environment:
      SCREENING_URL: http://screening-mock:9092
E
files=(-f deploy/compose.yml -f "$ovr")
dc() { docker compose "${files[@]}" "$@"; }
cleanup() { [[ "${M2_DOWN:-0}" == 1 ]] && dc down -v >/dev/null 2>&1; rm -rf "$work"; }
trap cleanup EXIT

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
  capmaker="$(svc payments-bff-svc "${PAYMENTS_BFF_SVC_SECRET:-horus-payments-bff-svc-demo}")"
  capchecker="$(svc payment-process-svc "${SERVICES_CLIENT_SECRET:-horus-services-demo}")"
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

# D1: payment-process must reach the screening adapter. A payment to Rohan, a saved payee at this bank, needs no step-up.
id="$(pay_own "m2-$run-pre" 100)"; s="$(settled "$id" 40)"
if [[ "$(brief "$s")" == "COMPLETED" ]]; then
  ok "S\$1.00 to a saved payee reaches the end (screening reachable)" "$id COMPLETED"
else
  bad "S\$1.00 to a saved payee reaches the end (D1)" "$id $(brief "$s"); $(dc logs --no-log-prefix payment-process 2>&1 | grep -o 'screening transport/timeout failure[^"]\{0,90\}' | head -1)"
  say "      workaround: SCREENING_URL=http://screening-mock:9092 for payment-process (demo override only; the product fix is a follow-up)"
  files=(-f deploy/compose.yml -f "$ovr" -f "$ovr2")
  dc up -d --wait payment-process >/dev/null 2>&1
  sleep 10; signin
  id="$(pay_own "m2-$run-pre2" 100)"; s="$(settled "$id" 60)"; expect "S\$1.00 to a saved payee after the workaround" "$(brief "$s")" COMPLETED "$id"
fi
# D4: a move between my own accounts is screened without a counterparty name.
id="$(api -H "Idempotency-Key: m2-$run-own" -d "{\"type\":\"OWN_TRANSFER\",\"fromAccountId\":\"$from\",\"toAccountId\":\"$to\",\"amount\":$(money 100),\"reference\":\"M2 own\"}" "$edge/v1/payments" | jq -r .paymentId)"
s="$(settled "$id" 40)"
if [[ "$(brief "$s")" == "COMPLETED" ]]; then ok "own transfer S\$1.00 between my two accounts" "$id COMPLETED"
else bad "own transfer S\$1.00 between my two accounts (D4)" "$id $(brief "$s"); $(dc logs --no-log-prefix payment-process 2>&1 | grep -o 'screening HTTP error status=400[^,]\{0,40\}' | head -1)"; fi

# D2: an operator token must carry the operator role.
tokens
[[ -n "$maker" && -n "$checker" ]] || { say "FAIL: operator sign-in did not return a token"; exit 1; }
roles="$(claim "$maker" realm_access.roles)"
if [[ "$roles" == *payments-operator* ]]; then
  ok "operator token carries the role payments-operator" "$roles"
else
  bad "operator token carries the role payments-operator (D2)" "realm_access is $roles; GET /api/v1/kill-switches answers $(op "$maker" GET /api/v1/kill-switches '' >/dev/null; echo "$http")"
  say "      workaround: add the built-in-style 'roles' client scope (realm roles mapper) to the payments-operator client through the admin API"
  adm="$(curl -sS -d grant_type=password -d client_id=admin-cli -d username=admin -d "password=${KEYCLOAK_ADMIN_PASSWORD:-admin-demo}" "$kcurl/realms/master/protocol/openid-connect/token" | jq -r .access_token)"
  kca() { curl -sS -o /dev/null -w '%{http_code}' -X "$1" -H "Authorization: Bearer $adm" -H 'Content-Type: application/json' ${3:+-d "$3"} "$kcurl/admin/realms/horus-bank$2"; }
  kca POST /client-scopes '{"name":"roles","protocol":"openid-connect","attributes":{"include.in.token.scope":"false"},"protocolMappers":[{"name":"realm roles","protocol":"openid-connect","protocolMapper":"oidc-usermodel-realm-role-mapper","config":{"claim.name":"realm_access.roles","multivalued":"true","jsonType.label":"String","access.token.claim":"true","id.token.claim":"false","userinfo.token.claim":"false"}}]}' >/dev/null
  sid="$(curl -sS -H "Authorization: Bearer $adm" "$kcurl/admin/realms/horus-bank/client-scopes" | jq -r '.[]|select(.name=="roles").id')"
  cid="$(curl -sS -H "Authorization: Bearer $adm" "$kcurl/admin/realms/horus-bank/clients?clientId=payments-operator" | jq -r '.[0].id')"
  kca PUT "/clients/$cid/default-client-scopes/$sid" >/dev/null
  tokens
  op "$maker" GET /api/v1/kill-switches '' >/dev/null
  expect "operator call after the workaround" "$http" 200 "GET /api/v1/kill-switches"
fi
# Bank caps need the scopes svc:payments.read and write, which the two operator users do not hold (D-101 says two operator users).
op "$maker" GET /api/v1/bank-limit-caps '' >/dev/null
bad "operator user op-maker can use the bank-caps API (D3)" "GET /api/v1/bank-limit-caps answers $http with the operator token (needs svc:payments.read); the demo proposes and approves caps with two service tokens with different subjects instead"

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
if [[ "$(brief "$s")" == "REJECTED LIMIT_EXCEEDED" ]]; then ok "S\$250.00 to another bank on the web is refused by the WEB cap on SG_FAST" "$id"
else bad "S\$250.00 to another bank on the web is refused by the WEB cap on SG_FAST (D5)" "$id $(accepted "$s"); the daily limit was reserved under limit type $(resv "$id"), not SG_FAST, so no SG_FAST cap or customer limit sees it"; fi
# D5 leaves the SG_FAST caps without effect on a pay-anyone payment. The same caps on the type the rule set returns today show the
# channel logic itself.
for ch in ALL:50000 WEB:20000 MOBILE:10000; do
  cid="$(op "$capmaker" POST /api/v1/bank-limit-changes "{\"limitType\":\"INTERNAL_TRANSFER\",\"channel\":\"${ch%%:*}\",\"dailyLimit\":$(money 100000),\"perPaymentLimit\":$(money "${ch##*:}"),\"reason\":\"M2 demo\"}" | jq -r '.changeId // empty')"
  [[ "$(decide "$cid")" == 200 ]] || bad "approve the INTERNAL_TRANSFER ${ch%%:*} cap" "http $http $body"
done
id="$(pay_dbs "m2-$run-cap2" 25100)"; s="$(settled "$id" 40)"
expect "same payment with the caps on INTERNAL_TRANSFER: WEB S\$200.00 beats ALL S\$500.00" "$(brief "$s")" "REJECTED LIMIT_EXCEEDED" "$id $(jq -r .reasonMessage <<<"$s")"
id="$(pay_dbs "m2-$run-cap3" 15000)"; s="$(settled "$id" 40)"
expect "S\$150.00 passes: the MOBILE S\$100.00 cap does not apply to the web" "$(accepted "$s")" ACCEPTED "$id $(jq -c '{status, hold: (.hold != null)}' <<<"$s")"

# ---------------------------------------------------------------------------------------------------------------------
step "3. Customer lower limits (#300, #484, D-104)"
api "$edge/v1/payments/limits" >/dev/null
say "      limits before: $(jq -c '[.limits[] | select(.limitType=="SG_FAST") | {limit: .limit.amountMinor, bankMaximum: .bankMaximum.amountMinor}]' <<<"$body")"
api -H "Idempotency-Key: m2-$run-low" -d "{\"limit\":$(money 3000)}" "$edge/v1/payments/limits/SG_FAST:set" >/dev/null
expect "lowering my own FAST limit to S\$30.00 applies at once" "$http $(jq -r .limit.amountMinor <<<"$body")" "200 3000"
id="$(pay_dbs "m2-$run-low1" 4102)"; s="$(settled "$id" 40)"
if [[ "$(brief "$s")" == "REJECTED LIMIT_EXCEEDED" ]]; then ok "S\$41.00 to another bank is refused by my own S\$30.00 limit" "$id $(jq -c '.limit | {daily, usedToday, remaining}' <<<"$s")"
else bad "S\$41.00 to another bank is refused by my own S\$30.00 limit (D5)" "$id $(accepted "$s"); reserved under limit type $(resv "$id"), so the SG_FAST limit does not see it"; fi
api -H "Idempotency-Key: m2-$run-over" -d "{\"limit\":$(money 99999999)}" "$edge/v1/payments/limits/SG_FAST:set" >/dev/null
expect "a limit above the bank maximum is refused" "$http $(jq -r .code <<<"$body")" "422 LIMIT_ABOVE_BANK_MAXIMUM" "no step-up asked, nothing changed"
tok="$(stepup CUSTOMER_LIMIT_RAISE '{"limitType":"SG_FAST","currency":"SGD","amountMinor":"8000"}')"
api -H "Idempotency-Key: m2-$run-raise" -d "{\"limit\":$(money 8000),\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/limits/SG_FAST:set" >/dev/null
expect "a raise to S\$80.00 is accepted but waits" "$http $(jq -r '[.limit.amountMinor, .pendingLimit.amountMinor] | @csv' <<<"$body")" '200 3000,8000' "pendingEffectiveAt $(jq -r .pendingEffectiveAt <<<"$body")"
[[ "$(jq -r .pendingEffectiveAt <<<"$body")" > "$(date -u +%Y-%m-%dT%H:%M)" ]] && ok "the raise starts later than now (24 h wait)" "$(jq -r .pendingEffectiveAt <<<"$body")" || bad "the raise starts later than now" "$body"
id="$(pay_dbs "m2-$run-low2" 5003)"; s="$(settled "$id" 40)"
if [[ "$(brief "$s")" == "REJECTED LIMIT_EXCEEDED" ]]; then ok "S\$50.00 is still refused while the raise waits (old limit holds)" "$id"
else bad "S\$50.00 is still refused while the raise waits (D5)" "$id $(accepted "$s"); reserved under limit type $(resv "$id")"; fi
api -H "Idempotency-Key: m2-$run-cancel" -d '{}' "$edge/v1/payments/limits/SG_FAST:cancel-raise" >/dev/null
expect "cancelling the raise keeps the lower limit, no step-up" "$http $(jq -r '[.limit.amountMinor, (.pendingLimit // "none")] | @csv' <<<"$body")" '200 3000,"none"'

# ---------------------------------------------------------------------------------------------------------------------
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
op "$capmaker" GET /api/v1/callback-holds '' >/dev/null
expect "a service token cannot use the operator hold API" "$http" 403

# ---------------------------------------------------------------------------------------------------------------------
step "5. Screening (#305, #487)"
id="$(pay_dbs "m2-$run-scr1" 2000 0123456789 "SANCTIONS Test Trading")"; s="$(settled "$id" 40)"
expect "a true screening hit is refused" "$(brief "$s")" "REJECTED PAYMENT_BLOCKED" "$id; the customer is not told why"
id="$(pay_dbs "m2-$run-scr2" 2000 0123456789 "POSSIBLE Match Holdings")"; sleep 12; s="$(status "$id")"
expect "a possible hit waits for review: not sent, not rejected" "$(jq -r .status <<<"$s")" PENDING "$id held for compliance review"

# ---------------------------------------------------------------------------------------------------------------------
tokens
step "6. Kill switch and operator block, maker-checker (#305, #487, D-101)"
op "$maker" POST /api/v1/kill-switch-changes '{"paymentType":"SG_FAST_ACCOUNT","killSwitch":true,"reason":"M2 demo: payment type off"}' >/dev/null
ks="$(jq -r '.changeId // empty' <<<"$body")"; expect "op-maker proposes switching SG_FAST_ACCOUNT off" "$http" 201 "$ks"
et="$(etag "$maker" "/api/v1/kill-switch-changes/$ks")"
op "$maker" POST "/api/v1/kill-switch-changes/$ks:approve" '' -H "If-Match: $et" >/dev/null
expect "the maker cannot approve their own change" "$http $(jq -r .code <<<"$body")" "422 FOUR_EYES_REQUIRED"
id="$(pay_dbs "m2-$run-ks0" 1501)"; s="$(settled "$id" 40)"
expect "nothing changes before the second person approves" "$(accepted "$s")" ACCEPTED "$id"
op "$checker" POST "/api/v1/kill-switch-changes/$ks:approve" '' -H "If-Match: $et" >/dev/null
expect "op-checker approves" "$http $(jq -r .status <<<"$body")" "200 APPROVED"
id="$(pay_dbs "m2-$run-ks1" 1502)"; s="$(settled "$id" 40)"
expect "a payment of the switched-off type is refused" "$(brief "$s")" "REJECTED PAYMENT_TYPE_SUSPENDED" "$id $(jq -r .reasonMessage <<<"$s")"
op "$maker" POST /api/v1/kill-switch-changes '{"paymentType":"SG_FAST_ACCOUNT","killSwitch":false,"reason":"M2 demo: back on"}' >/dev/null
ks2="$(jq -r '.changeId // empty' <<<"$body")"; et="$(etag "$checker" "/api/v1/kill-switch-changes/$ks2")"
op "$checker" POST "/api/v1/kill-switch-changes/$ks2:approve" '' -H "If-Match: $et" >/dev/null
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
expect "op-checker approves the block" "$http" 200 "$(jq -r .status <<<"$body")"
id="$(pay_dbs "m2-$run-blk1" 1504)"; s="$(settled "$id" 40)"
expect "a blocked customer's payment is refused" "$(brief "$s")" "REJECTED PAYMENT_BLOCKED" "$id"
et="$(etag "$checker" "/api/v1/payment-blocks/$blk")"
op "$checker" POST "/api/v1/payment-blocks/$blk:lift" '{"reason":"M2 demo: lifted"}' -H "If-Match: $et" >/dev/null
expect "the block is lifted" "$http" 200 "$(jq -r .status <<<"$body")"
op "$checker" GET "/api/v1/payment-control-audits" '' >/dev/null
say "      audit kinds written: $(jq -r '[.data[]? | .controlKind] | unique | join(", ")' <<<"$body")"
expect "every control change is in the audit trail" "$(jq -r '[.data[]? | .controlKind] | (index("PAYMENT_TYPE_SWITCH") != null)' <<<"$body")" true

# ---------------------------------------------------------------------------------------------------------------------
step "7. New-device cooling-off (#302, #483, D-104)"
say "      switching the flag on from the profile: tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml > deploy/.env"
tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml > deploy/.env
dc up -d --wait payment-process >/dev/null 2>&1
sleep 15; signin
id="$(pay_dbs "m2-$run-cool1" 5000)"; s="$(settled "$id" 40)"
expect "a payment to a new payee in the cooling-off is refused" "$(brief "$s")" "REJECTED COOLING_OFF_ACTIVE" "$id $(jq -r .reasonMessage <<<"$s")"
hrs="$(python3 -c 'import sys,datetime as d
o=d.datetime.fromisoformat(sys.argv[1].replace("Z","+00:00")); print(round((o-d.datetime.now(d.timezone.utc)).total_seconds()/3600))' "$(jq -r '.opensAt // "1970-01-01T00:00:00Z"' <<<"$s")")"
expect "it says when payments open again: about 12 hours from now (the regulatory floor)" "$hrs" 12 "opensAt $(jq -r .opensAt <<<"$s")"

# ---------------------------------------------------------------------------------------------------------------------
printf '\n== Result: %s PASS, %s FAIL\n' "$pass" "$fail"
[[ "$fail" == 0 ]]
