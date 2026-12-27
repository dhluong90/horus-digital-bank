#!/usr/bin/env bash
# Live browser checks against a running stack.  run.sh overseas | reopen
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
part() { # NAME: runs NAME.mjs, sets rc
  local try
  for try in 1 2; do
    signin_up; node "$1.mjs" >"$out/$1-$try.log" 2>&1; rc=$?
    ./guard.sh "$out/$1-$try.log" && cat "$out/$1-$try.log"
    echo "$1, try $try: exit $rc"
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
  *) sed -n '2,4p' "$0"; exit 2 ;;
esac
exit "$bad"
