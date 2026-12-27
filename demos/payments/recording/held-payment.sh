#!/usr/bin/env bash
# The bank's side of the held PayNow payment, through the API: there is no back-office screen for it (../SCRIPT.md, AT-10).
#   held-payment.sh payee               puts the payee of PAYNOW_CHECK_SAME ("number|full name|masked name|bank") in the simulated PayNow directory
#   held-payment.sh release PAYMENT_ID  one operator proposes to let the payment go, a different one approves
set -uo pipefail
cd "$(dirname "$0")/../../.." || exit 1
# shellcheck source=../../../tools/demo-lib.sh
. tools/demo-lib.sh
case "${1:-}" in
  payee)
    IFS='|' read -r number name masked bank <<<"${PAYNOW_CHECK_SAME:-}"
    [[ -n "$bank" ]] || die "PAYNOW_CHECK_SAME is not set"
    hub PUT /hub/v1/simulator/proxies "$(jq -nc --arg v "+65$number" --arg n "$name" --arg m "$masked" --arg b "$bank" '{proxyType:"MOBILE",proxyValue:$v,maskedName:$m,registeredName:$n,bankCode:$b}')" >/dev/null
    [[ "$http" == 2?? ]] || die "the PayNow directory answered $http" ;;
  release)
    id="${2:-}"; [[ "$id" == pmt_* ]] || die "no payment id"
    need_operator_port; tokens
    op "$maker" POST /api/v1/held-payment-decisions "{\"paymentId\":\"$id\",\"outcome\":\"RELEASE\",\"reason\":\"Demo: looked at it\"}" >/dev/null
    path="/api/v1/held-payment-decisions/$(jq -r '.decisionId // empty' <<<"$body")"
    [[ "$http" == 201 ]] || die "the first operator got $http"
    tag="$(etag "$checker" "$path")"
    op "$checker" POST "$path:approve" '' -H "If-Match: $tag" >/dev/null
    [[ "$http $(jq -r .status <<<"$body")" == "200 APPROVED" ]] || die "the second operator got $http"
    echo "two operators let the payment go" ;;
  *) sed -n '2,4p' "$0"; exit 2 ;;
esac
