#!/usr/bin/env bash
# First thin call through the four layers: BFF -> payment-process -> ledger -> core-mock.
set -euo pipefail
url="${BFF_URL:-http://localhost:8080}/v1/ping"
reply="$(curl -fsS "$url")"
echo "$reply" | jq -c .
chain="$(echo "$reply" | jq -r '[recurse(.downstream[]?) | .service] | join(" -> ")')"
expected="customer-bff -> payment-process -> ledger -> core-mock"
[[ "$chain" == "$expected" ]] || { echo "unexpected chain: $chain" >&2; exit 1; }
echo "OK: $chain"
