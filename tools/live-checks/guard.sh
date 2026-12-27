#!/usr/bin/env bash
# Removes a text file that holds a token, or wording that is for bank staff only. Exit 1 when a file was removed.
bad=0
for f in "$@"; do
  if grep -Eq 'gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AKIA[0-9A-Z]{16}|-----BEGIN [A-Z ]*PRIVATE KEY|(Bearer|Authorization:) +[A-Za-z0-9._~+/=-]{20,}|eyJ[A-Za-z0-9_-]{20,}' "$f" ||
     grep -Eiq 'scam|fraud|mule|sanction|screening|watch-?list|risk|signal|score|velocity|HELD_' "$f"; then
    rm -f "$f"; echo "removed before upload: $(basename "$f")"; bad=1
  fi
done
exit "$bad"
