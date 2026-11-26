#!/usr/bin/env bash
# Thin calls through the layers, entered at the edge (the only published port).
#   payments journey: edge -> payments-bff -> payment-process -> payments -> ledger -> core-mock
#   customer journey: edge -> customer-bff -> ledger -> core-mock
set -euo pipefail
edge="${EDGE_URL:-http://localhost:8080}"

check() { # path expected-chain
  local headers body chain
  headers="$(mktemp)"
  body="$(curl -fsS -D "$headers" "$edge$1")"
  echo "$body" | jq -c .
  grep -qi '^x-served-by: edge-gateway' "$headers" || { echo "response did not pass the edge" >&2; exit 1; }
  chain="$(echo "$body" | jq -r '[recurse(.downstream[]?) | .service] | join(" -> ")')"
  [[ "$chain" == "$2" ]] || { echo "unexpected chain: $chain (wanted $2)" >&2; exit 1; }
  echo "OK: edge-gateway -> $chain"
  rm -f "$headers"
}

check /v1/payments/ping "payments-bff -> payment-process -> payments -> ledger -> core-mock"
check /v1/ping "customer-bff -> ledger -> core-mock"
# Process and System paths are not routed at the edge (T-02).
[[ "$(curl -s -o /dev/null -w '%{http_code}' "$edge/process/v1/ping")" == 404 ]] && echo "OK: /process/v1/ping is 404 at the edge"
