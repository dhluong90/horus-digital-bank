#!/usr/bin/env bash
# Live browser checks against a running stack.  run.sh overseas | reopen | office | held | rows | paid
# Output goes to a file first and is shown only when guard.sh finds nothing that must stay out of a public log.
# Exit 4 of a script means the sign-in did not answer: that script is repeated once. Exit 1 is a failed check.
set -uo pipefail
cd "$(dirname "$0")" || exit 1
out="${OUT_DIR:?}"; export SHOTS_DIR="$out/screens"; mkdir -p "$SHOTS_DIR"
signin_up() {
  local ok=0 i
  for i in $(seq 60); do
    curl -fsS -m 5 -o /dev/null http://localhost:8180/realms/horus-bank/.well-known/openid-configuration 2>/dev/null && ok=$((ok + 1)) || ok=0
    (( ok >= 3 )) && return 0
    sleep 5
  done
  echo "the sign-in service did not answer"; return 1
}
part() { # NAME [ARGUMENT]: runs NAME.mjs, sets rc
  local try name="$1${2:+-$2}"
  for try in 1 2; do
    signin_up; node "$1.mjs" ${2:+"$2"} >"$out/$name-$try.log" 2>&1; rc=$?
    ./guard.sh "$out/$name-$try.log" && cat "$out/$name-$try.log"
    echo "$name, try $try: exit $rc"
    (( rc == 4 )) || return 0
    sleep 61
  done
}
bad=0
case "${1:-}" in
  overseas)
    # The overseas check moves the hub clock for good, and domestic payments are refused after that: the allowance goes first.
    part family; (( rc == 0 )) || bad=1
    sleep 75   # the edge allows 10 commands a minute per customer
    part overseas; (( rc == 0 )) || bad=1 ;;
  reopen) part reopen; (( rc == 0 )) || bad=1 ;;
  office)
    part office block; (( rc == 0 )) || bad=1; sleep 65
    part office money-back; (( rc == 0 )) || bad=1
    docker compose -f ../../deploy/compose.yml stop customer >/dev/null 2>&1
    echo "customer service: $(docker compose -f ../../deploy/compose.yml ps -a customer --format '{{.State}}')"
    part office no-name; (( rc == 0 )) || bad=1 ;;
  paid)
    # The acceptance steps themselves: the code is asked for, the receipt, both the balance and the entries of the core.
    cp customer.spec.ts ../../channels/customer-web/e2e/live-customer.spec.ts
    spec() { # RUN PATTERN WANTED
      ( cd ../../channels/customer-web && RUN="$1" SPACE=75000 E2E_BASE_URL=http://localhost:8080 SHOTS_DIR="$out/screens" \
          npx playwright test e2e/live-customer.spec.ts --project=phone --timeout=240000 -g "$2" --reporter=list ) >"$out/app-$1.log" 2>&1; rc=$?
      ./guard.sh "$out/app-$1.log" && cat "$out/app-$1.log"
      (( rc == 0 )) && grep -qE "^ *$3 passed" "$out/app-$1.log" && ! grep -qE '^ *[0-9]+ (failed|flaky|did not run)' "$out/app-$1.log" || bad=1
      echo "app $1: exit $rc"
    }
    spec R1 'AT-03|AT-04' 2; sleep 65
    spec X-bills 'sp-services' 1; sleep 65
    node paid.mjs >"$out/paid.log" 2>&1 || bad=1; cat "$out/paid.log"
    rm -f ../../channels/customer-web/e2e/live-customer.spec.ts ;;
  held) part office held; (( rc == 0 )) || bad=1 ;;
  rows)
    part office rows; (( rc == 0 )) || bad=1; sleep 65
    part family; (( rc == 0 )) || bad=1 ;;
  *) sed -n '2,4p' "$0"; exit 2 ;;
esac
exit "$bad"
