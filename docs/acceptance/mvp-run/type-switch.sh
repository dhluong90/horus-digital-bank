#!/usr/bin/env bash
# Stops or resumes "Pay Anyone to an account" through the operator API, by two people: type-switch.sh stop|resume
# For the customer who has the form open when the type is stopped (run SWITCH-OPEN). The screens of the same change are run "switch".
set -uo pipefail
source "${HORUS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}/tools/demo-lib.sh"
case "${1:-}" in stop) off=true ;; resume) off=false ;; *) die "usage: type-switch.sh stop|resume" ;; esac
need_operator_port; tokens
op "$maker" POST /api/v1/kill-switch-changes "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"killSwitch\":$off,\"reason\":\"Demo: $1\"}" >/dev/null
change="$(jq -r '.changeId // empty' <<<"$body")"
expect "one person proposes: $1" "$http" 201 "$change"
[[ -n "$change" ]] || demo_finish
tag="$(etag "$checker" "/api/v1/kill-switch-changes/$change")"
op "$checker" POST "/api/v1/kill-switch-changes/$change:approve" '' -H "If-Match: $tag" >/dev/null
expect "a second person approves: $1" "$http $(jq -r .status <<<"$body")" "200 APPROVED" "$change"
demo_finish
