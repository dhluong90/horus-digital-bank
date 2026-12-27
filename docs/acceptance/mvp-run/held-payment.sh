#!/usr/bin/env bash
# The operator's side of AT-10, through the API: the MVP has no back-office screen for it.
#   held-payment.sh call-back release|cancel PAYMENT_ID   a payment held for a call: one operator decides
#   held-payment.sh check release|refuse PAYMENT_ID       a payment held for a check: a maker proposes, a different person approves (#676)
# No row and no time in the database is changed. Any answer that is not the expected one ends the script with exit 1.
set -uo pipefail
source "${HORUS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}/tools/demo-lib.sh"
kind="${1:-}"; verb="${2:-}"; id="${3:-}"
[[ "$kind/$verb" =~ ^(call-back/(release|cancel)|check/(release|refuse))$ && "$id" == pmt_* ]] || die "usage: held-payment.sh call-back release|cancel ID, or check release|refuse ID"
need_operator_port; tokens
if [[ "$kind" == call-back ]]; then
  op "$maker" POST "/api/v1/callback-holds/$id:$verb" '{"reason":"Called the customer"}' >/dev/null
  want=RELEASED; [[ "$verb" == cancel ]] && want=CANCELLED
  expect "one operator decides after the call: $verb" "$http $(jq -r .status <<<"$body")" "200 $want" "$id"
  demo_finish
fi
outcome=RELEASE; [[ "$verb" == refuse ]] && outcome=REFUSE
for _ in $(seq 1 30); do   # the payment is held a moment after it was sent
  op "$maker" POST /api/v1/held-payment-decisions "{\"paymentId\":\"$id\",\"outcome\":\"$outcome\",\"reason\":\"Demo: looked at it\"}" >/dev/null
  [[ "$http" == 409 && "$(jq -r .code <<<"$body")" == PAYMENT_NOT_HELD ]] || break
  sleep 2
done
decision="$(jq -r '.decisionId // empty' <<<"$body")"
expect "the maker proposes: $outcome" "$http" 201 "$decision $(jq -r '.code // .status' <<<"$body")"
[[ -n "$decision" ]] || demo_finish
path="/api/v1/held-payment-decisions/$decision"
tag="$(etag "$maker" "$path")"
op "$maker" POST "$path:approve" '' -H "If-Match: $tag" >/dev/null
expect_re "the person who proposed cannot approve" "$http $(jq -r .code <<<"$body")" '^(403|422) ' "$http $(jq -r .code <<<"$body")"
tag="$(etag "$checker" "$path")"
op "$checker" POST "$path:approve" '' -H "If-Match: $tag" >/dev/null
expect "a second person approves" "$http $(jq -r .status <<<"$body")" "200 APPROVED" "$decision"
demo_finish
