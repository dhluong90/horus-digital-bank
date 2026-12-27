#!/usr/bin/env bash
# Shared helpers of the milestone demo scripts tools/demo-m3.sh, demo-m4.sh and demo-m5.sh. Source it; do not run it.
# Works with the bash 3.2 of macOS and the bash of ubuntu-latest. No associative arrays, no mapfile, no ${var,,}.
#
# What the helpers cover:
#   - one PASS or FAIL line per numbered check, a summary, and a non-zero exit when any check failed (demo_finish)
#   - the customer side through the edge on :8080 with the session cookie of Satish, with the edge's rate limit handled
#     (10 commands a minute per caller: the helper counts its own POSTs, waits before the 10th and repeats a 429)
#   - the bank side: the payments operator API on 127.0.0.1:8082 with a token of op-maker or op-checker (authorisation code with PKCE)
#   - the simulated hub's control API on 127.0.0.1:8092 with the acl-demo client (never through the edge)
# Needs a running stack from `make demo-up` (the payments port 8082 is published on 127.0.0.1 by deploy/compose.operator-port.yml,
# for the demo only), curl, jq, openssl and python3.

demo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
edge="${EDGE_URL:-http://localhost:8080}"
kc="${KEYCLOAK_URL:-http://localhost:8180}/realms/horus-bank/protocol/openid-connect"
payments="${PAYMENTS_URL:-http://127.0.0.1:8082}"
back_office="${BACK_OFFICE_URL:-http://localhost:8083}"
hubu="${PAYMENT_HUB_ACL_URL:-http://localhost:8092}"
code="${IAM_STEP_UP_SIMULATED_CODE:-246810}"
run="$(date +%s)"
work="$(mktemp -d)"; jar="$work/jar"
# The rate budget is shared by every demo script run on this machine (one edge, one caller): the count of POSTs lives in a fixed file,
# so demo-m6 started straight after demo-m5 still waits for the window to pass instead of hitting 429.
pace_file="${TMPDIR:-/tmp}/horus-demo-pace-$(id -u)"; [[ -f "$pace_file" ]] || echo "0 0" > "$pace_file"
pass=0; fail=0; nchecks=0
demo_cleanup_hooks=""   # names of functions a script wants run at exit, space separated
http=""; body=""

demo_cleanup() { local h; for h in $demo_cleanup_hooks; do "$h" >/dev/null 2>&1; done; rm -rf "$work"; }
trap demo_cleanup EXIT

say() { printf '%s\n' "$*"; }
step() { printf '\n== %s\n' "$*"; }
die() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }
ok() { nchecks=$((nchecks + 1)); pass=$((pass + 1)); printf 'PASS: %s %s\n      %s\n' "$nchecks" "$1" "${2:-}"; }
bad() { nchecks=$((nchecks + 1)); fail=$((fail + 1)); printf 'FAIL: %s %s\n      %s\n' "$nchecks" "$1" "${2:-}"; }
expect() { # label actual expected [evidence]
  if [[ "$2" == "$3" ]]; then ok "$1" "${4:-$2}"; else bad "$1" "expected '$3', got '$2'. ${4:-}"; fi
}
expect_re() { # label actual regex [evidence]
  if [[ "$2" =~ $3 ]]; then ok "$1" "${4:-$2}"; else bad "$1" "expected /$3/, got '$2'. ${4:-}"; fi
}
demo_finish() {
  printf '\n== %s checks: %s PASS, %s FAIL\n' "$nchecks" "$pass" "$fail"
  if (( fail == 0 )); then echo "RESULT: PASS"; exit 0; fi
  echo "RESULT: FAIL"; exit 1
}

need() { command -v "$1" >/dev/null 2>&1 || die "$1 is not installed"; }
need curl; need jq; need openssl; need python3

# ---- dates (BSD date on macOS, GNU date on Linux; the bank's day is Singapore's) ---------------------------------------
sgd_date() { # +N days -> YYYY-MM-DD
  TZ=Asia/Singapore date -v+"$1"d +%F 2>/dev/null || TZ=Asia/Singapore date -d "+$1 days" +%F
}
dow() { date -j -f %Y-%m-%d "$1" +%u 2>/dev/null || date -d "$1" +%u; }   # 1 Monday .. 7 Sunday
weekday_in() { # +N days, moved forward to a Monday to Friday
  local n="$1" d; d="$(sgd_date "$n")"
  while (( $(dow "$d") >= 6 )); do n=$((n + 1)); d="$(sgd_date "$n")"; done
  printf '%s' "$d"
}
saturday_after() { # first Saturday at least N days ahead
  local n="$1" d; d="$(sgd_date "$n")"
  while (( $(dow "$d") != 6 )); do n=$((n + 1)); d="$(sgd_date "$n")"; done
  printf '%s' "$d"
}

# ---- the customer side, through the edge -------------------------------------------------------------------------------
# The edge lets one caller send 10 commands (POST) a minute and answers 429 after that. pace counts our own POSTs (in a file, as the
# calls run in sub-shells) and waits for the window to pass before the 10th; a 429 that still comes is waited out and repeated.
pace() {
  local start n now; read -r start n < "$pace_file"; now="$(date +%s)"
  if (( now - start >= 60 )); then start="$now"; n=0; fi
  if (( n >= 9 )); then sleep $(( start + 62 - now )); start="$(date +%s)"; n=0; fi
  echo "$start $((n + 1))" > "$pace_file"
}
note_http() { # the answer in one line, once while it stays the same
  [[ -n "${HTTP_FACTS:-}" ]] || return 0
  local a u="" l; for a in "$@"; do [[ "$a" == http* ]] && u="${a%%\?*}"; done
  l="$([[ "$1" == 1 ]] && echo POST || echo GET) /${u#*://*/} $http $(jq -c '{paymentId,status,reasonCode,scheduledFor,code} | with_entries(select(.value != null))' 2>/dev/null <<<"$body")"
  [[ "$(tail -1 "$HTTP_FACTS" 2>/dev/null | cut -d' ' -f2-)" == "$l" ]] || echo "$(TZ=Asia/Singapore date +%T) $l" >>"$HTTP_FACTS"
}
call() { # curl args -> body; sets $http
  local out i a post=0
  for a in "$@"; do [[ "$a" == -d || "$a" == POST ]] && post=1; done
  for i in 1 2 3 4 5; do
    (( post )) && [[ -z "${nopace:-}" ]] && pace
    out="$(curl -sS -w '\n%{http_code}' "$@")"; http="${out##*$'\n'}"; body="${out%$'\n'*}"
    note_http "$post" "$@"
    [[ "$http" == 429 ]] || break
    sleep $((20 + i * 10))   # backoff: 30, 40, 50, 60, 70 seconds (the edge asks for about 31)
  done
  printf '%s' "$body"
}
api() { call -b "$jar" -H 'Content-Type: application/json' "$@"; }
signin() { # [user [password]]
  call -c "$jar" -o /dev/null -H 'Content-Type: application/json' \
    -d "{\"username\":\"${1:-satish}\",\"password\":\"${2:-${DEMO_USER_PASSWORD:-Satish-demo-1}}\"}" "$edge/v1/sessions" >/dev/null
}
status() { api "$edge/v1/payments/$1"; }
waitfor() { # paymentId seconds jq-condition -> the status that met it (or the last one); returns 1 when it never did
  local s i
  for i in $(seq 1 "$2"); do
    s="$(status "$1")"; jq -e "(.paymentId != null) and ($3)" >/dev/null 2>&1 <<<"$s" && { printf '%s' "$s"; return 0; }; sleep 1
  done
  printf '%s' "$s"; return 1
}
brief() { jq -r '"\(.status)\(if .reasonCode then " " + .reasonCode else "" end)"' <<<"$1"; }
stepup() { # action binding-json -> stepUpToken (the demo verifier takes the demo code)
  # Runs in this shell (output to a file), so $http survives; any non-2xx stops the demo with iam's own answer.
  local c t="$work/stepup.json"
  api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"action\":\"$1\",\"method\":\"PASSKEY\",\"binding\":$2}" "$edge/v1/payments/step-ups" >"$t"
  [[ "$http" == 2?? ]] || die "step-up start for $1 answered http $http: $(jq -r '.code // .title // .' "$t" 2>/dev/null || cat "$t"). On 429 STEP_UP_RATE_LIMITED, iam allows HORUS_IAM_STEP_UP_MAX_CHALLENGES_PER_WINDOW starts per window per customer (compose raises it for the demo)."
  c="$(jq -r .challengeId "$t")"
  api -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"proof\":\"$code\"}" "$edge/v1/payments/step-ups/$c/verify" >"$t"
  [[ "$http" == 2?? ]] || die "step-up verify for $1 answered http $http: $(jq -r '.code // .title // .' "$t" 2>/dev/null || cat "$t")"
  jq -r .stepUpToken "$t"
}
sign() { # paymentId: signs with Face ID
  local tok; tok="$(stepup PAYMENT_ORDER_SIGN "{\"paymentId\":\"$1\"}")"
  api -o /dev/null -H "Idempotency-Key: su-$run-$RANDOM" -d "{\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/$1/step-up"
}
finish() { # paymentId -> final status; signs when scoring asks for it, confirms a repeat warning
  local s i
  for i in 1 2 3; do
    s="$(waitfor "$1" 60 '.status != "PENDING" or .hold != null or .duplicate != null')"
    case "$(jq -r '.status' <<<"$s")" in
      PENDING_AUTH) sign "$1"; s="$(waitfor "$1" 60 '.status == "COMPLETED" or .status == "REJECTED"')"; break ;;
      PENDING)
        if [[ "$(jq -r '.duplicate != null' <<<"$s")" == true ]]; then
          api -o /dev/null -H "Idempotency-Key: su-$run-$RANDOM" -d '{"confirmed":true}' "$edge/v1/payments/$1/duplicate-answer"
        else break; fi ;;
      *) break ;;
    esac
  done
  printf '%s' "$s"
}
# Everything a payment's receipt says, as one text, for a plain-words check.
receipt_text() { api "$edge/v1/payments/$1/receipt" | jq -r '[.. | strings] | join("\n")'; }
money() { printf '{"currency":"SGD","amountMinor":%s}' "$1"; }

open_session() { # signs Satish in and finds his Everyday account in $from
  signin
  from="$(api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Everyday") | .accountId')"
  [[ -n "$from" && "$from" != null ]] || die "Satish's Everyday account not found: sign-in or the stack is not working (http $http)"
}
pay_dbs() { # key amountMinor [extra json fields, starting with a comma] -> paymentId (a payee at another bank, never saved)
  api -H "Idempotency-Key: $1" -d "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"$from\",\"amount\":$(money "$2"),\
\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},\"reference\":\"Demo\"${3:-}}" \
    "$edge/v1/payments" | jq -r '.paymentId // empty'
}
pay_own() { # key amountMinor -> paymentId (Rohan, a saved payee at this bank: no step-up in the normal case)
  api -H "Idempotency-Key: $1" -d "{\"type\":\"SG_FAST_ACCOUNT\",\"fromAccountId\":\"$from\",\"payeeId\":\"pye_01JD0000000000000000000001\",\
\"amount\":$(money "$2"),\"creditorAccount\":{\"accountNumber\":\"100-300001-5\",\"bankCode\":\"HORUSSGSG\",\"name\":\"Rohan Nair\"},\"reference\":\"Demo\"}" \
    "$edge/v1/payments" | jq -r '.paymentId // empty'
}

# ---- the bank side: operators on the payments API ----------------------------------------------------------------------
need_operator_port() {
  local c; c="$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 "$payments/actuator/health" 2>/dev/null)"
  [[ "$c" == 200 ]] || die "the payments operator API is not reachable at $payments (http $c). Start the stack with 'make demo-up', which publishes it on 127.0.0.1 for the demo."
}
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
tokens() { # access tokens last five minutes: fetch fresh ones before each section
  maker="$(optoken op-maker "${OPERATOR_MAKER_PASSWORD:-Maker-demo-1}")"; checker="$(optoken op-checker "${OPERATOR_CHECKER_PASSWORD:-Checker-demo-1}")"
  [[ -n "$maker" && -n "$checker" ]] || die "operator sign-in did not return a token (op-maker, op-checker)"
}
op() { # token method path [json] [extra curl args...] -> body; sets $http
  local nopace=1 t="$1" m="$2" p="$3" b="${4:-}"; shift 4 2>/dev/null || shift $#
  call -X "$m" -H "Authorization: Bearer $t" -H 'Content-Type: application/json' -H "Idempotency-Key: op-$run-$RANDOM" ${b:+-d "$b"} "$@" "$payments$p"
}
etag() { curl -sS -D - -o /dev/null -H "Authorization: Bearer $1" "$payments$2" | tr -d '\r' | awk 'tolower($1)=="etag:"{print $2}'; }

# ---- the simulated hub's control API ------------------------------------------------------------------------------------
hubtoken() {
  curl -sS -d grant_type=client_credentials -d client_id=acl-demo -d "client_secret=${ACL_DEMO_CLIENT_SECRET:-horus-acl-demo}" "$kc/token" | jq -r .access_token
}
hub() { # method path [json] -> body; sets $http
  local m="$1" p="$2" b="${3:-}" out
  [[ -n "${hubtok:-}" ]] || hubtok="$(hubtoken)"
  [[ -n "$hubtok" && "$hubtok" != null ]] || die "no hub control token (client acl-demo)"
  out="$(curl -sS -w '\n%{http_code}' -X "$m" -H "Authorization: Bearer $hubtok" -H 'Content-Type: application/json' ${b:+-d "$b"} "$hubu$p")"
  http="${out##*$'\n'}"; body="${out%$'\n'*}"; printf '%s' "$body"
}

# ---- the payments database, for the two demo-only moves of a clock ---------------------------------------------------
notifyq() { # partyId -> JSON of what the notification adapter sent to that party (demo only; the mock has no host port)
  docker compose -f "$demo_root/deploy/compose.yml" exec -T notify-mock wget -q -O - "http://localhost:9091/notify/v1/messages?partyId=$1&limit=200" 2>&1; }
pgq() { docker compose -f "$demo_root/deploy/compose.yml" exec -T postgres psql -U postgres -d payments -tAc "$1" 2>&1; }
