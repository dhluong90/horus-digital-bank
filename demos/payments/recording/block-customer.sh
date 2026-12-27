#!/usr/bin/env bash
# Pauses all payments of Satish for one hour, with two operators (../SCRIPT.md, AT-11). Prints "200 APPROVED".
set -uo pipefail
cd "$(dirname "$0")/../../.." || exit 1
# shellcheck source=../../../tools/demo-lib.sh
. tools/demo-lib.sh
tokens
op "$maker" POST /api/v1/payment-blocks '{"partyId":"C-1001","reason":"Demo: customer block","lapseAfterSeconds":3600}' >/dev/null
id="$(jq -r .blockId <<<"$body")"; tag="$(etag "$checker" "/api/v1/payment-blocks/$id")"
op "$checker" POST "/api/v1/payment-blocks/$id:approve" "" -H "If-Match: $tag" >/dev/null
answer="$http $(jq -r .status <<<"$body")"
echo "$answer"
[[ "$answer" == "200 APPROVED" ]]
