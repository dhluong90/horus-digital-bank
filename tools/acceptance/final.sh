#!/usr/bin/env bash
set -uo pipefail
W="${ACCEPT_TREE:?}"
R="${ACCEPT_RUNS:?}"
LOCK="${ACCEPT_LOCK:?}"
REPO=dhluong90/horus-digital-bank
WITH_PRS=(742 733 743 745 748 750 751 755 758 763 766 767 769 754 761)
PRS+=(737 764)     # the ones above are built on these two
export ACCEPT_WITH="${ACCEPT_WITH:-${WITH_PRS[*]}}"
BLOCKS=(1 2a 2b 3a 3b 4 5 6 7 8 10 11 12 13 14 15 16 17 18 9)    # 9 moves the hub clock and is always last
cd "$W" || exit 1
SHA="$(git rev-parse HEAD)"; OUT="$R/${SHA:0:8}"
say() { printf '%s %s\n' "$(TZ=Asia/Singapore date +%H:%M:%S)" "$*"; }
no() { say "REFUSED: $*"; exit 2; }

clock_ok() { # no start from 23:30 to 03:00 Singapore time, nor when the block would still run at 23:30 (#703, #715)
  local now="${ACCEPT_NOW:-$(TZ=Asia/Singapore date +%H%M)}" need="${1:-0}" m
  m=$(( 10#${now:0:2} * 60 + 10#${now:2:2} ))
  (( m >= 180 && m + need < 1410 ))
}
free_mb() { # Linux: the kernel's own estimate of what a new program can use; Mac: free, inactive and speculative pages
  local f="${ACCEPT_MEMINFO:-/proc/meminfo}"
  if [[ -r "$f" ]]; then awk '/^MemAvailable:/{printf "%d", $2/1024; ok=1} END{if (!ok) print 0}' "$f"
  else vm_stat | awk '/page size of/{p=$8} /Pages (free|inactive|speculative):/{gsub("\\.","",$NF); n+=$NF} END{printf "%d", n*p/1048576}'; fi
}
memory_ok() { # 4 GB available, twice, a minute apart
  local a b; a="$(free_mb)"; (( a >= 4096 )) || { say "memory: ${a} MB available"; return 1; }
  sleep "${ACCEPT_MEM_GAP:-60}"; b="$(free_mb)"; say "memory: ${a} MB, then ${b} MB available"; (( b >= 4096 ))
}

step() { # NAME COMMAND...
  local name="$1" log rc t0=$SECONDS; shift
  N=$((N + 1)); log="$B/$(printf %02d "$N")-$name.log"
  ( "$@" ) >"$log" 2>&1; rc=$?          # a sub-shell: a step never changes the folder or settings of the next
  if (( rc == 0 )) && grep -qE '^ *(FAIL|SKIP|SKIPPED|NOT RUN|NOT PROVEN)([: ]|$)' "$log"; then rc=90; fi
  if (( rc == 0 )); then say "  pass  $name ($((SECONDS - t0)) s)"
  else say "  FAIL  $name, exit $rc ($((SECONDS - t0)) s): $log"; FAILED=1; fi
  printf '%s\t%s\t%s\n' "$name" "$rc" "$((SECONDS - t0))" >>"$B/steps.tsv"
  return 0
}
pw() { # FILE URL SPACE RUN [playwright options]: every test meant for this RUN has to pass, and there is at least one
  local file="$1" url="$2" space="$3" run="$4" want j ok; shift 4
  cd "$W/channels/customer-web" || return 1
  export RUN="$run" E2E_BASE_URL="$url" SPACE="$space" SHOTS_DIR="$B/screens"
  want="$(npx playwright test "e2e/$file" --project=phone --list --reporter=json "$@" | jq '[.. | objects | select(.expectedStatus? == "passed")] | length')"
  j="$B/$run-$N.json"
  PLAYWRIGHT_JSON_OUTPUT_NAME="$j" npx playwright test "e2e/$file" --project=phone --workers=1 --retries=0 --reporter=list,json "$@" || return 1
  ok="$(jq -r '"\(.stats.expected) \(.stats.unexpected) \(.stats.flaky)"' "$j")"
  echo "tests of $run: $want wanted, passed unexpected flaky: $ok"
  [[ "$want" =~ ^[1-9][0-9]*$ && "$ok" == "$want 0 0" ]]
}
ui() { local r="$1" s="$2"; shift 2; step "app-$r" pw customer.spec.ts http://localhost:8080 "$s" "$r" "$@"; }
bo() { local r="$1"; shift; step "office-$r" pw backoffice.spec.ts http://localhost:8083 "" "$r" "$@"; }
sh_() { step "$(basename "$1" .sh)${2:+-$2}" bash "$@"; }
rest() { sleep "${1:-75}"; }           # the edge allows 10 commands a minute

put_specs() { cp docs/acceptance/mvp-run/{customer,backoffice}.spec.ts channels/customer-web/e2e/; }
drop_specs() { rm -f "$W/channels/customer-web/e2e/customer.spec.ts" "$W/channels/customer-web/e2e/backoffice.spec.ts"; }
new_stack() { local rc; tools/demo-payments.sh reset >"$B/00-reset.log" 2>&1; rc=$?; (( rc == 0 )) || { say "  FAIL  reset: $B/00-reset.log"; FAILED=1; }; put_specs; return $rc; }

bank_values() {
  local v; v="$(tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml)" || return 1
  v="$(grep -E '^[A-Z_]+=[A-Za-z0-9:/_.-]*$' <<<"$v" | sed 's/^NEW_DEVICE_COOLING_OFF_ENABLED=.*/NEW_DEVICE_COOLING_OFF_ENABLED=false/')"
  grep -q '^NEW_DEVICE_COOLING_OFF_ENABLED=false$' <<<"$v" || return 1
  printf '%s\n' "$v" >"$B/profile-values.txt"; set -a; eval "$v"; set +a
}
values_are_on() { # every value is in a running service that takes values from the profile
  local s real k ok=0
  real="$(for s in payment-process payments; do docker compose -f deploy/compose.yml exec -T "$s" env || exit 1; done)" || return 1
  while IFS= read -r k; do grep -qxF "$k" <<<"$real" && echo "OK: $k" || { echo "FAIL: $k is not in a running service"; ok=1; }; done <"$B/profile-values.txt"
  return $ok
}
bank_stack() { # a clean stack with the bank's values, checked in the running services
  bank_values || { say "  FAIL  the bank profile's values could not be read"; FAILED=1; return 1; }
  new_stack || return 1
  step bank-values values_are_on; (( FAILED == 0 ))
}
in_service() { docker compose -f deploy/compose.yml exec -T payment-process env | grep -qx "$1" && echo "OK: $1" || { echo "FAIL: $1 is not in the running service"; return 1; }; }
short_confirm() { # the shortest time to confirm a bank can set, on the running stack: only payment-process starts again
  STEP_UP_AFTER_RELEASE_TIMEOUT=PT5M docker compose -f deploy/compose.yml -f deploy/compose.operator-port.yml up -d --no-deps --no-build --wait --wait-timeout 180 payment-process || return 1
  in_service STEP_UP_AFTER_RELEASE_TIMEOUT=PT5M
}
earlier_payments() {
  ( source tools/demo-lib.sh; open_session; n=0
    for a in 101 102 103 104 105; do n=$((n + 1)); id="$(pay_dbs "earlier-$run-$n" "$a")"; expect_re "payment $n of 5" "$id" '^pmt_'; done
    demo_finish )
}
family_by_api() { # AT-22: the daily limit of S$2,000.00, payment by payment
  ( source tools/demo-lib.sh; signin satish
    from="$(api "$edge/v1/accounts" | jq -r '.data[] | select(.name=="Everyday") | .accountId')"
    n=0
    for c in "60000/REJECTED PER_PAYMENT_LIMIT_EXCEEDED" 50000/COMPLETED 40000/COMPLETED 49000/COMPLETED 48000/COMPLETED "47000/REJECTED LIMIT_EXCEEDED"; do
      amount="${c%%/*}"; n=$((n + 1))
      api -H "Idempotency-Key: fa-$run-l$n" -d '{"method":"PAYNOW_MOBILE","value":"+6591112222"}' "$edge/v1/payments/proxy-lookups" >"$work/look.json"
      look="$(jq -r '.lookupId // empty' "$work/look.json")"
      [[ -n "$look" ]] || die "no lookup: $(cat "$work/look.json")"
      id="$(api -H "Idempotency-Key: fa-$run-$n" -d "{\"type\":\"FAMILY_ALLOWANCE\",\"fromAccountId\":\"$from\",\"lookupId\":\"$look\",\"amount\":$(money "$amount")}" "$edge/v1/payments" | jq -r '.paymentId // empty')"
      expect "family allowance of $amount" "$(brief "$(finish "$id")")" "${c#*/}" "$id"
    done
    demo_finish )
}

minutes() { case $1 in 1) echo 15;; 2a) echo 20;; 2b) echo 13;; 3a) echo 9;; 3b) echo 25;; 4) echo 13;; 5) echo 16;; 6) echo 14;; 7) echo 30;; 8) echo 21;; 9) echo 21;; 10) echo 23;; 11) echo 15;; 12) echo 21;; 13) echo 13;; 14) echo 8;; 15) echo 14;; 16) echo 16;; 17) echo 17;; 18) echo 23;; esac; }
dev_keys() { tools/gen-dev-creditor-keys.sh && tools/gen-dev-mtls-certs.sh; }
block() {
  case $1 in
    1) bank_stack || return; ui R1 80000 --grep-invert "AT-09"; bo R1 ;;
    2a) bank_stack || return
       step edda-request tools/demo-payments.sh scene edda-request
       rest; sh_ docs/acceptance/mvp-run/pay-proxy-qr.sh; rest
       ui R4-giro-nowait ""; rest; ui R4-giro-change ""; rest; ui SWITCH-OPEN ""; rest
       bo switch; ui SWITCH ""; rest; SWITCH_TO=resume bo switch; ui SWITCH-BACK "" ;;
    2b) bank_stack || return
       CAP_DAILY=5000 CAP_PER=200 bo R2b; ui R2c 75000; rest
       CAP_WORD="Bill payment" CAP_DAILY=5000 CAP_PER=10 bo R2b; ui X-billcap ""
       bo tables ;;
    3a) bank_stack || return; step family-by-api family_by_api ;;
    3b) bank_stack || return; ui S 75000 ;;
    4) bank_stack || return; ui R1 "" -g "AT-09"; rest; ui HOLD 75000; rest; ui HOLD-LATER "" ;;
    5) bank_stack || return
       sh_ tools/demo-money-lock.sh; rest; ui R2 ""; sh_ tools/demo-m5.sh; bo tables-match
       bo block-ask; rest; ui R2b ""; bo approve-block; rest; ui R2b ""; bo block-lift; rest; ui R2b-LIFTED ""; rest; ui CHECK 75000 ;;
    6) bank_stack || return
       for s in no-answer hub-reject return-after-settle inbound-credit edda-request fx-expiry; do step "scene-$s" tools/demo-payments.sh scene "$s"; done
       rest; ui R4 ""; rest; ui R4-faults "" ;;
    7) bank_stack || return; ui APP 75000; ui APP-offered ""; bo menu ;;
    8) bank_stack || return; step scene-config-change tools/demo-payments.sh scene config-change; rest; ui CHANGED ""; rest; ui FAMILY 75000; rest
       ui BACK-ASK 75000; bo money-back; rest; ui BACK-READ 75000 ;;
    10) bank_stack || return; ui PAYNOW-CHECK 75000; step short-confirm short_confirm; rest; ui TIME-UP "" ;;
    11) bank_stack || return; step earlier-payments earlier_payments; rest; ui PAYNOW-CALL "" ;;
    12) bank_stack || return; ui X-bills 80000; rest; ui X-billsused ""; bank_stack || return; sh_ tools/demo-step-up.sh ;;
    13) step dev-keys dev_keys; sh_ tools/demo-m2.sh; put_specs; bo R3 ;;       # builds and starts its own clean stack from the profile
    14) bank_stack || return; sh_ tools/demo-m3.sh ;;
    15) bank_stack || return; sh_ docs/acceptance/mvp-run/on-its-day.sh ;;
    16) bank_stack || return; [[ " $ACCEPT_WITH " == *" 763 "* ]] || { say "  FAIL  the rule of this block is #763, which is not asked for"; FAILED=1; return; }; ui NEW-PAYEE 75000 ;;
    17) bank_stack || return; ui X-refusals ""; rest; ui X-type ""; rest; ui X-ownbill "" ;;
    18) bank_stack || return; ui W 75000; rest; sh_ docs/acceptance/mvp-run/later-codes.sh; sh_ docs/acceptance/mvp-run/request-date.sh ;;
    9) bank_stack || return; ui APP 75000 -g "FAST to another bank"; rest; ui O ""; rest; ui O-activity 75000; rest; sh_ tools/demo-m6.sh; ui O-credited "" ;;
  esac
}
HELD=0
clean_up() {
  (( HELD )) || return 0
  drop_specs
  docker compose -f "$W/deploy/compose.yml" logs --no-color >"$B/stack.log" 2>&1
  docker compose -f "$W/deploy/compose.yml" down -v >"$B/down.log" 2>&1
  rmdir "$LOCK"; HELD=0; say "lock freed"
}
run_block() ( # a sub-shell, so that one block's settings never reach the next
  say "asked for besides the base: ${ACCEPT_WITH:-nothing}"
  n="$1"; B="$OUT/block-$n-$(date +%m%d-%H%M%S)"; N=0; FAILED=0; mkdir -p "$B/screens"
  say "block $n: $(title "$n")"
  until mkdir "$LOCK" 2>/dev/null; do sleep 15; done
  HELD=1; trap clean_up EXIT; trap 'exit 130' INT TERM HUP
  t0=$SECONDS; say "lock taken"
  clock_ok "$(minutes "$n")" || { say "  REFUSED: block $n would still run at 23:30 Singapore time"; exit 2; }
  memory_ok || { say "  REFUSED: less than 4 GB available"; exit 2; }
  [[ "$(git rev-parse HEAD)" == "$SHA" ]] || { say "  REFUSED: the branch moved"; exit 2; }
  block "$n"
  [[ "$(git rev-parse HEAD)" == "$SHA" ]] || { say "  FAIL  the branch moved during the block"; FAILED=1; }
  (( N > 0 )) || FAILED=1
  if (( FAILED == 0 )); then printf '%s %s\n' "$SHA" "$B" >"$OUT/done-$n"; fi
  say "block $n: $( (( FAILED == 0 )) && echo PASS || echo FAIL ), $(( (SECONDS - t0) / 60 )) min with the lock"
  exit "$FAILED"
)

