#!/usr/bin/env bash
# Thin calls through the layers, entered at the edge (the only published port).
#   payments journey: edge -> payments-bff -> payment-process -> payments -> ledger -> core-mock
#   customer journey: edge -> customer-bff -> ledger -> core-mock
set -euo pipefail
edge="${EDGE_URL:-http://localhost:8080}"
keycloak="${KEYCLOAK_URL:-http://localhost:8180}"

# Token for the demo user Alice through the demo-only password-grant client.
token="$(curl -fsS "$keycloak/realms/horus-bank/protocol/openid-connect/token" \
  -d grant_type=password -d client_id=customer-bff \
  -d username=alice -d "client_secret=${CUSTOMER_BFF_CLIENT_SECRET:-horus-customer-bff-demo}" -d "password=${DEMO_USER_PASSWORD:-Alice-demo-1}" | jq -r .access_token)"
[[ -n "$token" && "$token" != null ]] || { echo "no token from Keycloak" >&2; exit 1; }

check() { # path expected-chain
  local headers body chain
  headers="$(mktemp)"
  body="$(curl -fsS -D "$headers" -H "Authorization: Bearer $token" "$edge$1")"
  echo "$body" | jq -c .
  grep -qi '^x-served-by: edge-gateway' "$headers" || { echo "response did not pass the edge" >&2; exit 1; }
  chain="$(echo "$body" | jq -r '[recurse(.downstream[]?) | .service] | join(" -> ")')"
  [[ "$chain" == "$2" ]] || { echo "unexpected chain: $chain (wanted $2)" >&2; exit 1; }
  echo "OK: edge-gateway -> $chain"
  rm -f "$headers"
}

check /v1/payments/ping "payments-bff -> payment-process -> payments -> ledger -> core-mock"
check /v1/ping "customer-bff -> ledger -> core-mock"
# The edge refuses a request without a token, and a forged one.
[[ "$(curl -s -o /dev/null -w '%{http_code}' "$edge/v1/ping")" == 401 ]] && echo "OK: /v1/ping without a token is 401"
[[ "$(curl -s -o /dev/null -w '%{http_code}' -H 'Authorization: Bearer forged.token.value' "$edge/v1/ping")" == 401 ]] && echo "OK: /v1/ping with a forged token is 401"
# Process and System paths are not routed at the edge (T-02).
[[ "$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $token" "$edge/process/v1/ping")" == 404 ]] && echo "OK: /process/v1/ping is 404 at the edge"
