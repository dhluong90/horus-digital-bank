#!/usr/bin/env bash
# Records everything on the real stack, then assembles the video. Usage:
#   run-all.sh              all runs, then ../review.mp4
#   run-all.sh R1b          one run again from its own reset (a retake)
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
reset() { note "fresh stack"; tools/demo-payments.sh reset; }

r1() { reset; film --run R1; }
r1b() {
  # Approvals run out after 20 seconds on this stack, so the expired approval takes 1 minute and not 5 and a half.
  note "fresh stack, short approvals"; STEP_UP_TIMEOUT=PT20S tools/demo-payments.sh reset
  STEP_UP_WAIT=60 log step-up tools/demo-step-up.sh; pause 90
  log at-22 "$here/at-22.sh"; pause 75
  log edda tools/demo-payments.sh scene edda-request; pause 75
  film --run R1b
}
r2() {
  reset
  log money-lock tools/demo-money-lock.sh; pause 60
  film --run R2 --group lock
  note "blocking the customer, with two operators"
  "$here/block-customer.sh"; pause 60
  film --run R2 --group block
}
r3() { log m2 tools/demo-m2.sh; pause 60; film --run R3; }
r4() {
  reset
  log scenes tools/demo-payments.sh scene all; pause 75
  film --run R4 --group after-scenes; pause 60
  log m0 tools/demo-m0.sh; pause 60
  log m3 tools/demo-m3.sh; pause 60
  log m4 tools/demo-m4.sh; pause 60
  log m5 tools/demo-m5.sh; pause 60
  film --run R4 --group after-m5; pause 60
  # Last: this scene runs tools/demo-m6.sh while its payment is on the way, and that moves the clock of the hub two days ahead for good.
  film --run R4 --group last
}
ready() {
  for c in node docker ffmpeg jq curl openssl python3 mvn; do command -v "$c" >/dev/null || { echo "$c is not installed"; exit 1; }; done
  # What a stack build and an earlier recording leave behind is not a change to the product or to the kit.
  [[ -z "$(git status --porcelain -- . ':!channels/*/tsconfig.tsbuildinfo' ':!demos/payments/review.mp4' ':!demos/payments/recording/chapters.txt' ':!demos/payments/recording/verdicts.json')" ]] || { echo "The working tree has changes. Record from a clean commit."; exit 1; }
  [[ -d channels/customer-web/node_modules/playwright-core ]] || npm ci --prefix channels/customer-web
  curl -fsS -m 15 -o /dev/null "https://fonts.googleapis.com/css2?family=Plus+Jakarta+Sans" || { echo "The typeface cannot be loaded: no internet"; exit 1; }
  node "$here/assemble.mjs" --labels
}
build() { note "assembling"; node "$here/assemble.mjs" || FPS=15 node "$here/assemble.mjs" --crf 30; }

case "${1:-all}" in
  all) ready; r1; r1b; r2; r3; r4; build ;;
  R1) ready; r1 ;; R1b) ready; r1b ;; R2) ready; r2 ;; R3) ready; r3 ;; R4) ready; r4 ;;
  assemble) build ;;
  *) sed -n '2,6p' "$0"; exit 2 ;;
esac
note "done"
