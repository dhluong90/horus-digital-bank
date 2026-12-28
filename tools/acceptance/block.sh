#!/usr/bin/env bash
# One acceptance block on a clean runner: block.sh 1, 2a ... 18. Writes the public part of the result to accept-out/.
# Public: the pass or fail line of each step, the times, and of a failed step the log, the error and the pictures.
# Lines with wording for bank staff are left out and counted. A picture is public only when the text of its page has none of that wording.
# Never public: container logs, profile values, logs of passed steps, and for blocks 4, 10 and 11 any picture or error text.
set -uo pipefail
n="${1:-}"; [[ "$n" =~ ^(1|2a|2b|3a|3b|[4-9]|1[0-8])$ ]] || { echo "usage: block.sh BLOCK"; exit 2; }
here="$(cd "$(dirname "$0")" && pwd)"
export ACCEPT_TREE="$(cd "$here/../.." && pwd)" ACCEPT_RUNS="$RUNNER_TEMP/accept" ACCEPT_LOCK="$RUNNER_TEMP/accept-lock"
# The payees come from one secret, NAME=value per line. Each part is masked in the log, and none is written to a public file.
while IFS='=' read -r k v; do
  [[ "$k" =~ ^(HELD_FOR|PAYNOW)_[A-Z_]+$ ]] || continue
  export "$k=$v"; IFS='|' read -ra parts <<<"$v"; echo "::add-mask::${parts[0]}"; echo "::add-mask::${parts[1]}"
done <<<"${ACCEPT_PAYEES:-}"; unset ACCEPT_PAYEES
case "$n" in 4|5|10|11) [[ -n "${HELD_FOR_CALL:-}" && -n "${HELD_FOR_CHECK:-}" && -n "${PAYNOW_CALL:-}" ]] || { echo "the payee settings are missing"; exit 2; } ;; esac
case "$n" in 10) [[ -n "${PAYNOW_CHECK_SAME:-}" && -n "${PAYNOW_CHECK_BEFORE:-}" && -n "${PAYNOW_CHECK_AFTER:-}" ]] || { echo "the payee settings are missing"; exit 2; } ;; esac
flagged=(-e 'scam|fraud|mule|sanction|screening|watch-?list|risk|signal|score|velocity|HELD_')
for v in "${HELD_FOR_CHECK:-}" "${HELD_FOR_CALL:-}"; do [[ -z "$v" ]] || flagged+=(-e "$(sed 's/[^A-Za-z0-9 ]/./g' <<<"${v#*|}")"); done
ACCEPT_LIB=1 source "$here/final.sh"
title() { echo "acceptance steps"; }
mkdir -p "$OUT"
public="$ACCEPT_TREE/accept-out"; mkdir -p "$public/screens"
run_block "$n" 2>&1 | sed "s#$ACCEPT_RUNS/##g" | tee "$public/run.txt"; rc="${PIPESTATUS[0]}"
shopt -s nullglob
back=0
page_is_clean() { # PICTURE: the text of the page was kept, and it has no flagged wording
  local page; page="$(dirname "$1")/$(basename "$1" .png | sed -E 's/^[0-9]+x[0-9]+-//').page"
  [[ -s "$page" ]] && ! grep -Eiq "${flagged[@]}" "$page"
}
for dir in "$OUT/block-$n-"*/; do
  cp "$dir/steps.tsv" "$public/" 2>/dev/null
  grep -h '^PROBE ' "$dir"*.log | tee -a "$public/run.txt"
  while IFS=$'\t' read -r name code _; do
    [[ "$code" == 0 ]] || cp "$dir"[0-9][0-9]-"$name.log" "$public/"
  done <"${dir}steps.tsv"
  grep -q 'FAIL  reset' "$public/run.txt" && cp "$dir/00-reset.log" "$public/"
  for p in "$dir"screens/*.png; do b="$(basename "$p")"
    if [[ "$n" =~ ^(4|10|11)$ ]] || ! page_is_clean "$p" || [[ "$b" != *FAIL* && "$b" =~ (hold|held|check|call|later) ]]; then back=$((back + 1)); continue; fi
    cp "$p" "$public/screens/"
  done
  [[ "$n" =~ ^(4|10|11)$ ]] || for p in "$dir"screens/FAIL-*.txt; do cp "$p" "$public/"; done
done
echo "pictures kept back: $back" | tee -a "$public/run.txt"
for f in "$public"/*.log "$public"/FAIL-*.txt; do
  echo "$(basename "$f"): $(grep -Eic "${flagged[@]}" "$f") lines left out"; grep -Eiv "${flagged[@]}" "$f" >"$f.new"; mv "$f.new" "$f"
done | tee -a "$public/run.txt"
"$here/guard.sh" "$public"/*.log "$public"/*.txt || true
exit "$rc"
