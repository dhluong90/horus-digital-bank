#!/usr/bin/env bash
# Shows a text file only when it holds no token, no wording for bank staff and none of the settings the run was given.
bad=0
settings=(); IFS='|' read -ra parts <<<"${HELD_FOR_CHECK:-}|${PAYNOW_CHECK_SAME:-}"
for v in "${parts[@]}"; do (( ${#v} < 4 )) || settings+=(-e "$v"); done
if (( ${#settings[@]} )) && grep -Fiq "${settings[@]}" "$1"; then bad=1; fi
grep -Eq 'gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY|(Bearer|Authorization:) +[A-Za-z0-9._~+/=-]{20,}|eyJ[A-Za-z0-9_-]{20,}' "$1" && bad=1
grep -Eiq 'scam|fraud|mule|sanction|screening|watch-?list|risk|signal|score|velocity|HELD_' "$1" && bad=1
if (( bad )); then echo "the text of this run is withheld"; rm -f "$1"; exit 1; fi
cat "$1"
