#!/usr/bin/env bash
# One acceptance block on a clean runner: block.sh 1, 2a ... 14. Writes the public part of the result to accept-out/.
# Public: the pass or fail line of each step, the times, the pictures, and the log of a failed step when guard.sh finds nothing in it.
# Never public: container logs, profile values, logs of passed steps, pictures of a payment on hold.
set -uo pipefail
n="${1:-}"; [[ "$n" =~ ^(1|2a|2b|3a|3b|[4-9]|1[0-5])$ ]] || { echo "usage: block.sh BLOCK"; exit 2; }
here="$(cd "$(dirname "$0")" && pwd)"
export HTTP_FACTS="$RUNNER_TEMP/http-facts.txt"
export ACCEPT_TREE="$(cd "$here/../.." && pwd)" ACCEPT_RUNS="$RUNNER_TEMP/accept" ACCEPT_LOCK="$RUNNER_TEMP/accept-lock"
# The payees come from one secret, NAME=value per line. Each part is masked in the log, and none is written to a public file.
while IFS='=' read -r k v; do
  [[ "$k" =~ ^(HELD_FOR|PAYNOW)_[A-Z_]+$ ]] || continue
  export "$k=$v"; IFS='|' read -ra parts <<<"$v"; echo "::add-mask::${parts[0]}"; echo "::add-mask::${parts[1]}"
done <<<"${ACCEPT_PAYEES:-}"; unset ACCEPT_PAYEES
case "$n" in 4|5|10|11) [[ -n "${HELD_FOR_CALL:-}" && -n "${HELD_FOR_CHECK:-}" && -n "${PAYNOW_CALL:-}" ]] || { echo "the payee settings are missing"; exit 2; } ;; esac
ACCEPT_LIB=1 source "$here/final.sh"
title() { echo "acceptance steps"; }
mkdir -p "$OUT"
public="$ACCEPT_TREE/accept-out"; mkdir -p "$public/screens"
run_block "$n" 2>&1 | sed "s#$ACCEPT_RUNS/##g" | tee "$public/run.txt"; rc="${PIPESTATUS[0]}"
shopt -s nullglob
withheld=0
for dir in "$OUT/block-$n-"*/; do
  cp "$dir/steps.tsv" "$public/" 2>/dev/null
  for p in "$dir"screens/*.png; do [[ "$n" =~ ^(4|10|11)$ || "$(basename "$p")" =~ (hold|held|check|call|later|FAIL) ]] && { withheld=$((withheld + 1)); continue; }; cp "$p" "$public/screens/"; done
  while IFS=$'\t' read -r name code _; do
    [[ "$code" == 0 ]] || cp "$dir"[0-9][0-9]-"$name.log" "$public/"
  done <"${dir}steps.tsv"
  cp "$dir"[0-9][0-9]-*day*.log "$public/"; [[ ! -f "$HTTP_FACTS" ]] || cp "$HTTP_FACTS" "$public/http-facts.log"
  grep -q 'FAIL  reset' "$public/run.txt" && cp "$dir/00-reset.log" "$public/"
done
echo "pictures kept back: $withheld" | tee -a "$public/run.txt"
for f in "$public"/*day*.log "$public/http-facts.log"; do [[ -f "$f" ]] || continue
  words='scam|fraud|mule|sanction|screening|watch-?list|risk|signal|score|velocity|HELD_'
  echo "$(basename "$f"): $(grep -Eic "$words" "$f") lines left out"; grep -Eiv "$words" "$f" >"$f.new"; mv "$f.new" "$f"
done | tee -a "$public/run.txt"
logs=("$public"/*.log "$public/run.txt")
"$here/guard.sh" "${logs[@]}" || true
exit "$rc"
