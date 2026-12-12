#!/usr/bin/env bash
# Contract gate, per pull request (docs/architecture/api-design-principles.md, CT-01, CT-02, CT-07):
#   1. lint every OpenAPI contract with api/.spectral.yaml and validate every AsyncAPI contract;
#   2. fail on a breaking change against the same file on the base ref.
# Usage: api/check-contracts.sh [base-ref]        (default: origin/main)
# Needs Node 22 (for npx) and oasdiff 1.41 on PATH.
set -euo pipefail

export ASYNCAPI_METRICS=false

base="${1:-origin/main}"
root="$(git rev-parse --show-toplevel)"
cd "$root"

spectral=(npx -y @stoplight/spectral-cli@6.15.0)
asyncapi=(npx -y @asyncapi/cli@6.3.1)
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

list() { git ls-files --cached --others --exclude-standard -- "$@" | sort -u; }
openapi_files="$(list '*/api/openapi.yaml' ':(glob)libs/adapter-sdk/api/*.yaml')"
asyncapi_files="$(list '*/api/asyncapi.yaml' ':(glob)libs/adapter-sdk/api/events/*.yaml')"

if [[ -z "$openapi_files" && -z "$asyncapi_files" ]]; then
  echo "No contracts in the repository yet; nothing to check."
  exit 0
fi

status=0

if [[ -n "$openapi_files" ]]; then
  echo "== CT-01 Spectral lint"
  # shellcheck disable=SC2086
  "${spectral[@]}" lint --ruleset api/.spectral.yaml --fail-severity=warn $openapi_files || status=1

  echo "== CT-02 breaking changes against $base"
  command -v oasdiff >/dev/null || { echo "oasdiff is not on PATH" >&2; exit 2; }
  for f in $openapi_files; do
    if git cat-file -e "$base:$f" 2>/dev/null; then
      git show "$base:$f" > "$tmp/base.yaml"
      # A contract may carry a one-time, per-operation exception list next to it (see api/README.md).
      ign=(); [[ -f "$(dirname "$f")/oasdiff-err-ignore.txt" ]] && ign=(--err-ignore "$(dirname "$f")/oasdiff-err-ignore.txt")
      oasdiff breaking "$tmp/base.yaml" "$f" --fail-on ERR ${ign[@]+"${ign[@]}"} || { echo "breaking change in $f" >&2; status=1; }
    else
      echo "$f: new contract, no base to compare"
    fi
  done
fi

if [[ -n "$asyncapi_files" ]]; then
  echo "== CT-01 AsyncAPI validate and CT-07 event compatibility against $base"
  for f in $asyncapi_files; do
    "${asyncapi[@]}" validate "$f" --fail-severity=error || status=1
    if git cat-file -e "$base:$f" 2>/dev/null; then
      git show "$base:$f" > "$tmp/base-async.yaml"
      "${asyncapi[@]}" diff "$tmp/base-async.yaml" "$f" --type all -f json --no-error 2>/dev/null \
        | node api/event-compat.mjs "$f" || status=1
    else
      echo "$f: new contract, no base to compare"
    fi
  done
fi

exit "$status"
