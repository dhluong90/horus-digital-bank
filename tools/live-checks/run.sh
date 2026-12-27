#!/usr/bin/env bash
# run.sh settings | run: the payees come from the settings of the run, and every part of them is masked in the log.
set -uo pipefail; cd "$(dirname "$0")"
while IFS='=' read -r k v; do [[ "$k" == PAYNOW_CHECK_SAME ]] && PAYNOW_CHECK_SAME="${v%$'\r'}"; done <<<"${ACCEPT_PAYEES:-}"; unset ACCEPT_PAYEES
IFS='|' read -ra parts <<<"${HELD_FOR_CHECK:-}|${PAYNOW_CHECK_SAME:-}"
for p in "${parts[@]}"; do [[ -z "$p" ]] || echo "::add-mask::$p"; done
[[ "${HELD_FOR_CHECK:-}" == *'|'* ]] && echo "account payee: present" || { echo "account payee: missing"; exit 2; }
[[ "${PAYNOW_CHECK_SAME:-}" == *'|'*'|'*'|'* ]] && echo "PayNow payee: present" || { echo "PayNow payee: missing"; exit 2; }
[[ "${1:-}" == run ]] || exit 0
export HELD_FOR_CHECK PAYNOW_CHECK_SAME
rc=0; node confirm.mjs >"$RUNNER_TEMP/confirm.log" 2>&1 || rc=$?
./guard.sh "$RUNNER_TEMP/confirm.log" || rc=3
exit "$rc"
