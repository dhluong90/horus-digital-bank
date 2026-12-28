#!/usr/bin/env bash
# Records everything on the real stack, then assembles the video. Usage:
#   run-all.sh              all runs, then ../review.mp4
#   run-all.sh R3           one run from its own fresh stack (a retake, or one job on a runner)
#   run-all.sh assemble     only the last step
# Every run drops the data of the demo stack. Nothing else may use the stack, or this machine's address at the edge, while it records.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"
cd "$repo"
began="$(date +%s)"

note() { printf '\n[%3d min] %s\n' $(( ($(date +%s) - began) / 60 )) "$*"; }
pause() { note "waiting $1 s for the edge limit"; sleep "$1"; }
log() { local name="$1"; shift; note "$*"; "$here/capture.sh" "$name" "$@"; }
film() { note "recording $*"; node "$here/record.mjs" "$@"; }
# Starts from empty data with the settings of the bank profile, and proves that the running service has them. The wait after a new phone
# stays off (D-140): the demo sign-in does not name the phone, so every payment to a new payee would be refused. demo-m2.sh shows that wait.
profile_values="$(tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml | grep -v '^NEW_DEVICE_')"
grep -qx 'SCAM_ENABLED=true' <<<"$profile_values" || { echo "The bank profile gives no settings for the checks of a payment"; exit 1; }
while IFS= read -r kv; do export "${kv?}"; done <<<"$profile_values"
reset() {
  note "fresh stack, settings of the bank profile"; tools/demo-payments.sh reset
  local real kv; real="$(docker compose -f deploy/compose.yml exec -T payment-process env)"
  while IFS= read -r kv; do
    [[ "$kv" != SCAM_* ]] || grep -qxF "$kv" <<<"$real" || { echo "The running service does not have ${kv%%=*} of the bank profile"; exit 1; }
  done <<<"$profile_values"
  grep -qx 'NEW_DEVICE_COOLING_OFF_ENABLED=false' <<<"$real" || { echo "The wait after a new phone is on"; exit 1; }
}

r1() { reset; if [[ -n "${ONLY:-}" ]]; then film $(for s in $ONLY; do printf -- "--scene %s " "$s"; done); else film --run R1; fi; }
r2() { reset; film --run R2; }
r3() { reset; log edda tools/demo-payments.sh scene edda-request; pause 75; film --run R3; }
r4() {
  # Approvals run out after 20 seconds on this stack, so the expired approval takes 1 minute and not 5 and a half.
  STEP_UP_TIMEOUT=PT20S reset
  STEP_UP_WAIT=60 log step-up tools/demo-step-up.sh; pause 60
  log m0 tools/demo-m0.sh
}
r5() { reset; log at-22 "$here/at-22.sh"; }
r6() {
  reset
  log money-lock tools/demo-money-lock.sh; pause 60
  film --run R6 --group lock
  note "blocking the customer, with two operators"
  "$here/block-customer.sh"; pause 60
  film --run R6 --group block
}
r7() { tools/gen-dev-creditor-keys.sh >/dev/null; tools/gen-dev-mtls-certs.sh >/dev/null; log m2 tools/demo-m2.sh; pause 60; film --run R7; }
r8() { reset; log scenes "$here/faults.sh"; pause 60; film --run R8; }
r9() {
  reset
  log config-change tools/demo-payments.sh scene config-change; pause 60
  log m4 tools/demo-m4.sh; pause 60
  log m5 tools/demo-m5.sh; pause 60
  film --run R9
}
r10() { reset; log m3 tools/demo-m3.sh; pause 60; film --run R10; }
# Last on a shared machine: the overseas scene runs tools/demo-m6.sh while its payment is on the way, and that moves the clock of the hub.
r11() {
  [[ -n "${PAYNOW_CHECK_SAME:-}" ]] || { echo "PAYNOW_CHECK_SAME is not set: the payee of the held payment"; exit 1; }
  reset; film --run R11
}
ready() {
  for c in node docker ffmpeg jq curl openssl python3 mvn; do command -v "$c" >/dev/null || { echo "$c is not installed"; exit 1; }; done
  # What a stack build and an earlier recording leave behind is not a change to the product or to the kit.
  [[ -z "$(git status --porcelain -- . ':!channels/*/tsconfig.tsbuildinfo' ':!demos/payments/review.mp4' ':!demos/payments/recording/chapters.txt' ':!demos/payments/recording/verdicts.json')" ]] || { echo "The working tree has changes. Record from a clean commit."; exit 1; }
  [[ -d channels/customer-web/node_modules/playwright-core ]] || npm ci --prefix channels/customer-web
  curl -fsS -m 15 -o /dev/null "https://fonts.googleapis.com/css2?family=Plus+Jakarta+Sans" || { echo "The typeface cannot be loaded: no internet"; exit 1; }
  node "$here/assemble.mjs" --labels
  local now; now="$(TZ=Asia/Singapore date +%H%M)"
  (( 10#$now >= 300 && 10#$now < 2300 )) || { echo "Not between 23:00 and 03:00 Singapore time: a payment would cross midnight"; exit 1; }
}
build() { note "assembling"; node "$here/assemble.mjs" || FPS=15 node "$here/assemble.mjs" --crf 30; }

case "${1:-all}" in
  all) ready; r1; r2; r3; r4; r5; r6; r7; r8; r9; r10; r11; build ;;
  R[1-9]|R1[01]) ready; "r${1#R}" ;;
  assemble) build ;;
  *) sed -n '2,6p' "$0"; exit 2 ;;
esac
note "done"
