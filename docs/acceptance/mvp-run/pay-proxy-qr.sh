#!/usr/bin/env bash
# AT-03 and AT-04 by script: tools/demo-pay-proxy-qr.sh as it ships, with every command it sends written down.
# The edge takes 10 commands a minute from one address. With the bank profile's settings each payment needs a code, so the script sends more
# than 10, and it does not look at the answer to its own signing call. This wrapper prints method, path and HTTP status of every command,
# waits for the next minute before the 10th, and fails when a command was refused by the limit or a signing call was not accepted.
# The checks and the payments are those of the script. Start it a minute after the last command of anything else.
set -uo pipefail
root="${HORUS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}"
export SEEN="$(mktemp -d)"; trap 'rm -rf "$SEEN"' EXIT
echo "0 0" >"$SEEN/window"; : >"$SEEN/commands"
curl() { # in place of curl inside the script: same arguments, same output, same exit code
  local a url="" send=0 rc start n now status
  for a in "$@"; do case "$a" in http://*|https://*) url="$a" ;; -d) send=1 ;; esac; done
  if (( send == 0 )); then command curl "$@" | tee "$SEEN/last-read"; return "${PIPESTATUS[0]}"; fi
  read -r start n <"$SEEN/window"; now="$(date +%s)"
  if (( now - start >= 62 )); then start=$now; n=0; fi
  if (( n >= 9 )); then sleep $(( start + 62 - now )); start="$(date +%s)"; n=0; fi
  echo "$start $((n + 1))" >"$SEEN/window"
  command curl -D "$SEEN/head" "$@"; rc=$?
  status="$(awk '/^HTTP\//{s=$2} END{print s}' "$SEEN/head")"
  printf '%s HTTP %s POST %s\n' "$(date +%H:%M:%S)" "${status:-none}" "${url#*://*/}" | tee -a "$SEEN/commands" >&2
  return $rc
}
export -f curl
bash "$root/tools/demo-pay-proxy-qr.sh"; rc=$?
if (( rc != 0 )); then echo "the last payment read: $(jq -c '{status, reasonCode}' "$SEEN/last-read" 2>/dev/null)"; fi
signed="$(grep -cE ' HTTP 2[0-9][0-9] POST v1/payments/pmt_[A-Za-z0-9]+/step-up$' "$SEEN/commands")"
echo "commands sent: $(grep -c . "$SEEN/commands"), signing calls accepted: $signed"
if grep -E ' HTTP 429 ' "$SEEN/commands"; then echo "FAIL: the limit of the edge answered a command"; rc=1; fi
if grep -E '/step-up$' "$SEEN/commands" | grep -vE ' HTTP 2[0-9][0-9] '; then echo "FAIL: a signing call was not accepted"; rc=1; fi
if (( signed < 2 )); then echo "FAIL: the PayNow and the QR payment were not both signed"; rc=1; fi
exit $rc
