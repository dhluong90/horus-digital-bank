#!/usr/bin/env bash
# Money Lock (AT-12), entered at the edge like the app: locked funds cannot be sent; unlock needs step-up and a wait.
#   1. lock:         Satish locks S$3,000.00 on Everyday (the core places a lien).
#   2. availability: the balance and what is left to use answer 200, the lock taken off.
#   3. available:    S$10.00 from the same account is inside what is left and COMPLETES.
#   4. locked:       a payment above what is left, still inside the balance, is REJECTED FUNDS_LOCKED with the locked-money wording.
#   5. unlock:       a verified step-up starts the wait; the lock is UNLOCKING and unlockAt is the policy wait (48 hours) away.
# Needs `make demo-up` running (edge 8080, Keycloak 8180), curl and jq. Run `tools/demo-payments.sh reset` first for a clean book:
# the lock is refused when Everyday already has one (409 MONEY_LOCK_ALREADY_ON).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/demo-lib.sh"

req() { api "$@" >"$work/b"; b="$(cat "$work/b")"; }   # runs in this shell, so $http survives

open_session
lock_minor=300000

step "1. lock S\$3,000.00 on Everyday"
req -H "Idempotency-Key: ml-$run-lock" -d "{\"accountId\":\"$from\",\"amount\":$(money $lock_minor)}" "$edge/v1/payments/money-locks"
expect "lock placed" "$http $(jq -r .status <<<"$b")" "201 LOCKED" "$(jq -c '{lockId,status,amount}' <<<"$b")"
lock_id="$(jq -r '.lockId // empty' <<<"$b")"
[[ -n "$lock_id" ]] || die "no lock id: $b"

step "2. availability"
req "$edge/v1/payments/money-locks/availability?accountId=$from"
expect "availability answers" "$http" "200" "$(jq -c . <<<"$b")"
balance="$(jq -r '.balance.amountMinor' <<<"$b")"; avail="$(jq -r '.availableBalance.amountMinor' <<<"$b")"
expect "available is the balance less the lock" "$avail" "$((balance - lock_minor))"

step "3. S\$10.00 from the available money"
id="$(pay_dbs "ml-$run-small" 1000)"; [[ "$id" == pmt_* ]] || die "payment not accepted"
s="$(finish "$id")"
expect "S\$10.00 inside the available money completes" "$(brief "$s")" "COMPLETED" "$id"

step "4. a payment that needs the locked money"
over=$((avail - 1000 + 100))   # more than is left after the S$10.00, less than the balance
(( over < balance )) || die "the account has too little money for this step"
id="$(pay_dbs "ml-$run-over" "$over")"; [[ "$id" == pmt_* ]] || die "payment not accepted"
s="$(finish "$id")"
expect "refused as locked money" "$(brief "$s")" "REJECTED FUNDS_LOCKED" "$id"
expect_re "the customer is told the money is locked, not a generic decline" "$(jq -r .reasonMessage <<<"$s")" "money you have locked" ""

step "5. unlock needs a step-up and a wait"
req -H "Idempotency-Key: ml-$run-nostep" -d '{}' "$edge/v1/payments/money-locks/$lock_id:request-unlock"
expect "no step-up, no unlock" "$http $(jq -r .code <<<"$b")" "422 STEP_UP_REQUIRED"
tok="$(stepup MONEY_LOCK_UNLOCK "{\"lockId\":\"$lock_id\"}")"
req -H "Idempotency-Key: ml-$run-unlock" -d "{\"stepUpToken\":\"$tok\"}" "$edge/v1/payments/money-locks/$lock_id:request-unlock"
expect "unlock requested" "$http $(jq -r .status <<<"$b")" "200 UNLOCKING" "$(jq -c '{status,unlockRequestedAt,unlockAt}' <<<"$b")"
hours="$(jq -r '((.unlockAt | sub("\\.[0-9]+Z$";"Z") | fromdateiso8601) - (.unlockRequestedAt | sub("\\.[0-9]+Z$";"Z") | fromdateiso8601)) / 3600 | floor' <<<"$b")"
expect "the wait is 48 hours" "$hours" "48"
req "$edge/v1/payments/money-locks/$lock_id"
expect "the money stays locked during the wait" "$(jq -r .status <<<"$b")" "UNLOCKING"

demo_finish
