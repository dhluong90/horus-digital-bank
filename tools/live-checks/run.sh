#!/usr/bin/env bash
# Live browser checks against a running stack.  run.sh overseas | reopen | blocks | money-back | held | rows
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
  session) for p in signout failed reload fourEyes; do part session "$p"; (( rc == 0 )) || bad=1; done ;;
  session-expiry) part session expiry; (( rc == 0 )) || bad=1 ;;
  reopen) part reopen; (( rc == 0 )) || bad=1 ;;
  blocks)
    part office block; (( rc == 0 )) || bad=1
    docker compose -f ../../deploy/compose.yml stop customer >/dev/null 2>&1
    echo "customer service: $(docker compose -f ../../deploy/compose.yml ps -a customer --format '{{.State}}')"
    part office no-name; (( rc == 0 )) || bad=1 ;;
  money-back) part office money-back; (( rc == 0 )) || bad=1 ;;
  held) part office held; (( rc == 0 )) || bad=1 ;;
  rows)
    part office rows; (( rc == 0 )) || bad=1; sleep 65
    part family; (( rc == 0 )) || bad=1 ;;
  *) sed -n '2,4p' "$0"; exit 2 ;;
esac
exit "$bad"
