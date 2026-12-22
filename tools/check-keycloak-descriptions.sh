#!/usr/bin/env bash
# Fails when any description in deploy/keycloak/*.json is longer than 255 characters.
# Keycloak stores descriptions in a VARCHAR(255) column; a longer one aborts the realm import and the stack never starts.
set -euo pipefail
cd "$(dirname "$0")/.."
bad=$(jq -r '.. | objects | select((.description? | type) == "string" and (.description | length) > 255)
  | "\(.description | length) chars: \(.name // .clientId // .id // "?")"' deploy/keycloak/*.json)
if [ -n "$bad" ]; then
  echo "Keycloak descriptions over 255 characters:" >&2
  echo "$bad" >&2
  exit 1
fi
