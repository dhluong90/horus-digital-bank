#!/usr/bin/env bash
# Is the product of two recorded commits the same except for the demo script of the payment plans?
#   same-product.sh <first commit> <second commit>
# Prints both commits and every file that differs outside demos/payments and the recording workflow. Succeeds only if that is
# nothing, or tools/demo-m3.sh alone. The assembly runs it when the clips come from two commits (TWO_COMMITS="<first> <second>").
set -euo pipefail
cd "$(dirname "$0")/../../.."
[[ $# -eq 2 ]] || { sed -n '2,3p' "$0"; exit 2; }
a="$(git rev-parse --verify "$1^{commit}")"; b="$(git rev-parse --verify "$2^{commit}")"
echo "first commit:  $a"
echo "second commit: $b"
diff="$(git diff --name-only "$a" "$b" -- . ':!demos/payments' ':!.github/workflows/record.yml')"
echo "files that differ outside demos/payments and the recording workflow:"
if [[ -z "$diff" ]]; then echo "  (none)"; else sed 's/^/  /' <<<"$diff"; fi
if [[ -z "$diff" || "$diff" == "tools/demo-m3.sh" ]]; then echo "same product: yes"; else echo "same product: NO"; exit 1; fi
