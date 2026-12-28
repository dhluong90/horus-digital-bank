#!/usr/bin/env bash
# Milestone 5 of the payments goal (#332): an unknown payment is resolved by a second user with hub evidence, and the day's books are
# matched against the hub. Every call goes to the payments operator API as op-maker or op-checker. One PASS or FAIL line per check.
#
#   1  the repair queue lists the unknown payment (seed case) with reason, age and amount
#   2  a checker cannot claim a case (403)
#   3  the maker claims it and holds a lease
#   4  a hub status check is stored as evidence
#   5  the maker prepares RELEASE on that evidence: AWAITING_APPROVAL
#   6  the maker cannot approve their own preparation (403)
#   7  a second user (op-checker) approves: the case is DONE, the order FAILED NOT_RECEIVED_BY_HUB, nothing sent to the hub again
#   8  the audit holds both users, the maker's steps and the checker's approval
#   9  payment search with a filter and a cursor
#  10  the trace of a payment shows process, hub and audit steps in time order
#  11  the trace shows the rule decisions with rule set and version
#  12  an evidence file is exported with a reason, names masked
#  13  a match run lists matched, mismatched and missing orders
#  14  a run is idempotent for the day
#  15  a mismatch opens a repair case and changes no order
#  16  the operator API without a token answers 401
#
# The unknown payment is the one the seed loads (pmt_01JD0000000000000000SEED01, S$250.00, case rpr_01JD0000000000000000SEED01). It can be
# resolved once: a second run on the same stack stops at check 1 and says so. Run `make demo-reset` for a fresh seed.
# Timing. The hub is asked for its own status, so nothing waits for a real day; the match run is for today's business date. (The daily timer, #734, matches only the day before from 06:00, so it never meets this run.)
#
# Expected today: this script encodes the behaviour the issues ask for. Check 11 fails on a main where the payment process cannot
# report its rule decisions (payments answers 403), and passes after the scope fix.
#
# Needs `make demo-up` running (edge 8080, payments 8082 on 127.0.0.1, hub 8092, Keycloak 8180), curl, jq, openssl, python3.
set -uo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/demo-lib.sh"

need_operator_port
step "0. Sign in and make two payments to look at"
open_session
c1=$((run % 90 + 10))
p1="$(pay_own "m5-$run-a" $((300 + c1)))"; p2="$(pay_own "m5-$run-b" $((400 + c1)))"
[[ -n "$p1" && -n "$p2" ]] || die "the customer's two payments were not accepted (http $http $body)"
f1="$(finish "$p1")"; f2="$(finish "$p2")"
expect "two payments of Satish ran to the end" "$(brief "$f1") / $(brief "$f2")" "COMPLETED / COMPLETED" "$p1 $p2"
tokens

case_id=rpr_01JD0000000000000000SEED01; seed_pay=pmt_01JD0000000000000000SEED01; seed_e2e=E2E01JD0000000000000000SEED   # the seed order's own endToEndId (payments R__demo_seed.sql)

# ----------------------------------------------------------------------------------------------------------------------
step "1 to 8. Resolve an unknown payment with a second person"
op "$maker" GET "/api/v1/repair-cases?status=OPEN&limit=100" >/dev/null
row="$(jq -c --arg c "$case_id" '[.data[]? | select(.caseId == $c)][0] // empty' <<<"$body")"
[[ -n "$row" ]] || die "the seed case $case_id is not open (http $http). It resolves once: run 'make demo-reset' for a fresh seed."
expect "the queue lists the unknown payment with reason, age and amount" \
  "$(jq -r '"\(.kind) \(.amount.amountMinor // .amount) ageing=\(.ageing != null)"' <<<"$row")" "UNKNOWN_OUTCOME 25000 ageing=true" "$(jq -c '{reasonCode, openedAt, ageing}' <<<"$row")"
op "$checker" POST "/api/v1/repair-cases/$case_id:claim" >/dev/null
expect "a checker cannot claim the case" "$http" 403
op "$maker" POST "/api/v1/repair-cases/$case_id:claim" >/dev/null
expect "the maker claims it and holds a lease" "$http $(jq -r '(.claimedBy != null) and (.leaseUntil != null)' <<<"$body")" "200 true" "lease until $(jq -r '.leaseUntil // empty' <<<"$body")"
op "$maker" POST "/api/v1/repair-cases/$case_id:check-hub" >/dev/null
chk="$(jq -r '.checkId // empty' <<<"$body")"
expect "a hub status check is stored as evidence" "$http $(jq -r '"\(.source) \(.hubStatus)"' <<<"$body")" "200 OPERATOR_CHECK NOT_FOUND" "$chk"
op "$maker" POST "/api/v1/repair-cases/$case_id:prepare" "{\"action\":\"RELEASE\",\"reasonCode\":\"NOT_RECEIVED_BY_HUB\",\"note\":\"Hub has no order\",\"hubCheckId\":\"$chk\"}" >/dev/null
expect "RELEASE is prepared on that evidence and waits for approval" "$http $(jq -r '.status // empty' <<<"$body")" "200 AWAITING_APPROVAL"
op "$maker" POST "/api/v1/repair-cases/$case_id:approve" '{"note":"self"}' >/dev/null
expect "the maker cannot approve their own preparation" "$http" 403
# The seed order was handed to the hub once, long ago, so its trace holds one "Handed to the hub" step before the release.
# "Nothing sent again" means the number of hub steps does not change when the release is approved.
op "$checker" GET "/api/v1/ops/payments/$seed_pay/trace" >/dev/null
hub_before="$(jq -r '[.steps[]? | select(.kind == "HUB")] | length' <<<"$body")"
op "$checker" POST "/api/v1/repair-cases/$case_id:approve" '{"note":"Hub evidence checked"}' >/dev/null
expect "a second user approves and the case is DONE" "$http $(jq -r '.status // empty' <<<"$body")" "200 DONE"
op "$checker" GET "/api/v1/ops/payments/$seed_pay/trace" >/dev/null
expect "the order is released as FAILED" "$(jq -r '.status // empty' <<<"$body")" FAILED "$(jq -r '[.steps[]?.title] | map(select(test("Hub|hub"))) | join(", ")' <<<"$body")"
hub_after="$(jq -r '[.steps[]? | select(.kind == "HUB")] | length' <<<"$body")"
expect "nothing was sent to the hub again" "$hub_after" "${hub_before:-none}" "hub steps in the trace before and after the approval: ${hub_before:-none}, $hub_after"
op "$checker" GET "/api/v1/repair-cases/$case_id" >/dev/null
expect "the audit holds the maker's steps and the checker's approval, by two users" \
  "$(jq -r '[.audit[]? | .actorRole] | (index("MAKER") != null and index("CHECKER") != null)' <<<"$body") $(jq -r '[.audit[]? | select(.actorRole != "SYSTEM") | .actor] | unique | length' <<<"$body")" "true 2" \
  "$(jq -c '[.audit[]? | {action, actorRole}]' <<<"$body")"

# ----------------------------------------------------------------------------------------------------------------------
step "9 to 12. Find a payment and follow it"
op "$maker" GET "/api/v1/ops/payments?status=SETTLED&limit=1" >/dev/null
cursor="$(jq -r '.nextCursor // empty' <<<"$body")"; first="$(jq -r '.data[0].paymentId // empty' <<<"$body")"
expect "search with a status filter returns one page of one, all SETTLED" "$http $(jq -r '[.data[]?.status] | (length == 1 and all(. == "SETTLED"))' <<<"$body")" "200 true" "first=$first nextCursor=${cursor:-none} $(jq -c '[.data[]? | {paymentId, status}]' <<<"$body" 2>/dev/null | cut -c1-200)"
if [[ -n "$cursor" ]]; then
  op "$maker" GET "/api/v1/ops/payments?status=SETTLED&limit=1&cursor=$cursor" >/dev/null
  second="$(jq -r '.data[0].paymentId // empty' <<<"$body")"
  if [[ -n "$second" && "$second" != "$first" ]]; then ok "the cursor leads to the next payment" "$first then $second"; else bad "the cursor leads to the next payment" "http $http $first then '$second'"; fi
else bad "the cursor leads to the next payment" "no nextCursor although at least two payments completed (answer: $(printf %s "$body" | cut -c1-200))"; fi
op "$maker" GET "/api/v1/ops/payments/$p1/trace" >/dev/null
expect "the trace is in time order" "$(jq -r '[.steps[]?.at] == ([.steps[]?.at] | sort)' <<<"$body")" true "$(jq -r '.steps | length' <<<"$body") steps"
# Opening a trace is audited AFTER the trace is built (D-128), so the first read of a payment has no AUDIT step; the second read does.
op "$maker" GET "/api/v1/ops/payments/$p1/trace" >/dev/null
expect "opening a trace is audited: the next read shows OPENED_TRACE" "$(jq -r '[.steps[]? | select(.kind == "AUDIT" and .title == "OPENED_TRACE")] | length >= 1' <<<"$body")" true "$(jq -c '[.steps[]?.kind] | unique' <<<"$body")"
# The own-bank payment p1 never goes to the hub, so process, hub and audit steps are read on the seed order (created, handed to the hub, repaired).
op "$maker" GET "/api/v1/ops/payments/$seed_pay/trace" >/dev/null
steps="$(jq -c '[.steps[]?.kind] | unique' <<<"$body")"
expect "the trace shows process, hub and audit steps" "$(jq -r '(index("PROCESS") != null and index("HUB") != null and index("AUDIT") != null)' <<<"$steps")" true "$steps"
# The process reports each rule decision after the order; give the outbox a minute.
rules=""
for _ in $(seq 1 30); do
  op "$maker" GET "/api/v1/ops/payments/$p1/trace" >/dev/null
  rules="$(jq -c '[.steps[]? | select(.kind == "RULE") | {title, ruleSet: .detail.ruleSet, version: .detail.ruleSetVersion}]' <<<"$body")"
  [[ "$(jq -r 'length' <<<"${rules:-[]}")" -ge 1 ]] && break; sleep 2
done
expect "the trace shows the rule decisions with rule set and version" "$(jq -r 'length >= 1 and all(.ruleSet != null and .version != null)' <<<"${rules:-[]}")" true "${rules:-none}"
op "$maker" POST "/api/v1/ops/payments/$p1:export-evidence" '{"reason":"M5 demo review"}' >/dev/null
expect "an evidence file is exported with a reason and a fingerprint, masked" "$http $(jq -r '"\(.reason) \(.unmasked) \(.fingerprint != null) \(.fileName != null)"' <<<"$body")" "200 M5 demo review false true true" "$(jq -r '.fileName // empty' <<<"$body")"

# ----------------------------------------------------------------------------------------------------------------------
step "13 to 15. Match the day against the hub"
today="$(sgd_date 0)"
# An order only the hub holds, and one the hub settled that we marked FAILED (the order just released).
hub POST /hub/v1/simulator/orders "{\"endToEndId\":\"m5-$run-hubonly\",\"amount\":$(money 7700)}" >/dev/null
expect "the hub is given an order only it holds" "$http" 201
hub POST /hub/v1/simulator/orders "{\"endToEndId\":\"$seed_e2e\",\"amount\":$(money 25000),\"hubStatus\":\"ACSC\"}" >/dev/null
expect "the hub is given a settled order for the released payment" "$http" 201
op "$maker" POST /api/v1/ops/match-runs "{\"businessDate\":\"$today\"}" >/dev/null
run1="$(jq -r '.runId // empty' <<<"$body")"
expect "a match run for $today lists matched and the differences" "$http $(jq -r '(.matched >= 1) and ((.mismatched + .hubOnly + .oursOnlyExceptions) >= 1)' <<<"$body")" "201 true" \
  "$(jq -c '{matched, mismatched, hubOnly, oursOnlyExceptions}' <<<"$body")"
op "$maker" POST /api/v1/ops/match-runs "{\"businessDate\":\"$today\"}" >/dev/null
expect "the same day again is the same run" "$(jq -r '.runId // empty' <<<"$body")" "${run1:-none}"
op "$maker" GET "/api/v1/ops/match-runs/${run1:-x}/items?limit=100" >/dev/null
# Only a line with an order of ours can go to repair (a hub-only line answers 422 NO_ORDER_TO_REPAIR); the answer is {item, repairCase}.
item="$(jq -r '[.data[]? | select(.outcome == "MISMATCH" and .needsWork and .paymentId != null)][0].itemId // empty' <<<"$body")"
outcomes="$(jq -c '[.data[]?.outcome] | unique' <<<"$body")"
if [[ -n "$item" ]]; then
  op "$maker" POST "/api/v1/ops/match-items/$item:open-repair" >/dev/null
  case_new="$(jq -r '.repairCase.caseId // .item.repairCaseId // empty' <<<"$body")"
  expect "a mismatch opens a repair case" "$([[ "$http" == 20* && -n "$case_new" ]] && echo yes || echo "no (http $http)")" yes "$case_new, outcomes in the run $outcomes; answer $(printf %s "$body" | cut -c1-160)"
else bad "a mismatch opens a repair case" "no MISMATCH item that needs work; outcomes in the run $outcomes"; fi
op "$maker" GET "/api/v1/ops/payments/$seed_pay/trace" >/dev/null
expect "opening the case changed no order" "$(jq -r '.status // empty' <<<"$body")" FAILED "$seed_pay"

# ----------------------------------------------------------------------------------------------------------------------
step "16. No token"
c="$(curl -sS -o /dev/null -w '%{http_code}' "$payments/api/v1/repair-cases?status=OPEN")"
expect "the operator API without a token answers 401" "$c" 401
demo_finish
