# M2 acceptance record: Limits and Protection (#309)

Second run of 15 Dec 2026 (UTC) by Tín (QA) against `main` at `1f05235` (the D1 to D5 fixes #494 and #495 merged) plus this branch. Real stack from a clean state: `docker compose down -v`, every image rebuilt, volumes dropped, Keycloak recreated from the realm, then `tools/demo-m2.sh` end to end. `make demo` on the same build ended `SMOKE PASSED`. Every customer call goes through the edge on `localhost:8080` with the session cookie of the user named (the payments BFF, then payment-process, payments, the hub and core simulators). Every bank-side call goes to the payments operator API, published on `127.0.0.1:8082` only for the run, with a token of `op-maker` or `op-checker` (authorisation code with PKCE) as D-101 describes.

**Result: 55 checks pass, 0 fail, 0 not run.** The first run of the same day (48 pass, 7 fail) found five product defects, D1 to D5; all five are fixed on `main` and their checks now pass without a workaround. This run changed the script in four ways, none of which weakens a check: the workarounds for D1 and D2 are gone, the bank caps are proposed and approved by `op-maker` and `op-checker` (D3), section 3 runs after section 6 (see gap 10), and the checks of the own-account audit row and of the SG_FAST refusal were added.

## What the run shows

| Control (issue) | Check | Result |
|---|---|---|
| Fresh stack | Every container healthy; S$1.00 to a saved payee reaches `COMPLETED` (screening reachable, D1 fixed in #494); operator token carries `payments-operator` (D2); `op-maker` reads `GET /api/v1/bank-limit-caps` with `200` (D3) | Pass |
| Own-account exemption (D-110, D4 fixed in #495) | An own transfer of S$1.00 completes; `payments.pay_screening_exemption` holds one row for it: `EXEMPT_OWN_ACCOUNT`, rule `SCR-OWN-ACCOUNT-EXEMPT`, products `EVERYDAY,SAVINGS`; an `UPDATE` of the row is refused (`append-only`); the payment to the saved payee left no row | Pass |
| Repeat warning (#482, #488, #303) | The same S$43.21 to a saved payee is warned, not sent: `PENDING` with the customer's own earlier payment, payee masked `Rohan N***`; "send again" is `202` and the repeat is `COMPLETED`; "don't send" ends it `REJECTED DUPLICATE_DECLINED`; a second answer is `409 PAYMENT_NOT_WAITING`; another customer reading it gets `404` | Pass |
| Channel caps with four-eyes (#481, #299, D5 fixed in #495) | The proposer cannot approve their own cap (`422 FOUR_EYES_REQUIRED`); no cap before approval; three caps (ALL, WEB, MOBILE) in force after; a S$250.00 payment on the web is refused by the WEB S$200.00 cap on `SG_FAST` (`REJECTED LIMIT_EXCEEDED`); S$150.00 passes although over the MOBILE S$100.00 cap | Pass |
| Customer lower limits (#484, #300) | Lowering my FAST limit to S$30.00 applies at once; **S$41.00 to another bank is refused by that limit** and S$50.00 is still refused while a raise waits; a limit above the bank maximum is `422 LIMIT_ABOVE_BANK_MAXIMUM`; a raise to S$80.00 needs step-up, is accepted and waits (`pendingEffectiveAt` 24 h away); cancelling it keeps the lower limit | Pass |
| Call-back hold (#486, #304) | A payment to a mule-listed account is held (`callBackBy`, `holdExpiresAt`); the customer read names no reason, score or signal; the operator reads the hold with its score, releases it, and the payment carries on; a second hold moved past its expiry is cancelled by the system (`EXPIRED`, `system:hold-expiry`), the payment ends `REJECTED HOLD_CANCELLED`, a later decision is `409 CALLBACK_HOLD_STATE_CONFLICT`, a service token gets `403` | Pass |
| Screening (#487, #305) | A true hit ends `REJECTED PAYMENT_BLOCKED` with no reason shown; a possible hit stays `PENDING`, held for review | Pass |
| Kill switch and operator block (#487, #305) | Maker proposes SG_FAST_ACCOUNT off, cannot approve their own, nothing changes until `op-checker` approves, then `REJECTED PAYMENT_TYPE_SUSPENDED`; switching back on needs both and payments work again; block of Satish: same two-person rule, `REJECTED PAYMENT_BLOCKED`, lift works; audit kinds `BANK_LIMIT_CAP`, `OPERATOR_BLOCK`, `PAYMENT_TYPE_SWITCH` are written | Pass |
| New-device cooling-off (#483, #302) | Flag switched on from the profile: a payment to a new payee is `REJECTED COOLING_OFF_ACTIVE` and `opensAt` is 12 hours away (the regulatory floor) | Pass |
| Money Lock (D-102, #306) | Not covered. The demo never locks or unlocks money: no step-up unlock, no 48 h wait, no cancel of an unlock and no alerts are run. This is a gap, not a pass (see gap 11) | Gap |

## Defects of the first run

All five are fixed on `main`. None is open.

| Id | Defect | Fixed in | Now shown by |
|---|---|---|---|
| D1 | `payment-process` had no `SCREENING_URL` in `deploy/compose.yml` | #494 | S$1.00 to a saved payee `COMPLETED`; `make demo` ends `SMOKE PASSED` |
| D2 | The realm had no `roles` client scope, so operator calls were `403` | #494 | Operator token carries `["payments-operator"]` |
| D3 | The operator users could not use the bank-caps API | #494 | `op-maker` reads and proposes caps; `op-checker` approves |
| D4 | An own-account transfer was screened with no name and refused | #495 | Own transfer `COMPLETED` with an `EXEMPT_OWN_ACCOUNT` audit row |
| D5 | Limit type and channel were not passed to the `pay-limits` rule set, so every payment was reserved as `INTERNAL_TRANSFER` | #495 | The WEB cap and the customer's S$30.00 limit refuse pay-anyone payments on `SG_FAST` |

## Known gaps

These are not covered by the pass count.

1. **Screen 19 is dropped (D-109)**: a signing mismatch stays `PENDING_AUTH` and `STEP_UP_INVALID`, so there is no screen to check. **Screens 26 and 27 and the masked phone on screen 25** are still in progress and were not checked.
2. **Raise wait elapsing.** The 24 hour wait before a raise starts (and the apply job) was shown to be set, not to elapse. Business-date rollover was not exercised.
3. **Hold expiry uses a database clock move.** `hold_expires_at` is moved 25 hours back in `payments.pay_callback_hold`; the sweep then cancels it. The sweep and the process reacting to it are real; the passing of time is not.
4. **MOBILE channel.** The edge signs customers in as the web client, so only WEB is exercised. The MOBILE cap is shown not to apply to a web payment; a mobile payment is not run.
5. **New-device cooling-off with a real device.** The realm has no `device_id` mapper, so every device counts as bound now and the check fails closed. The 12 hour refusal is shown; the end of the period, a known older device and a re-activated token are not. The own-account exemption from the cooling-off is not checked here. Cooling-off for adding a payee and raising a limit (D-104) is a named follow-up and is not tested.
6. **Scam scoring changes later payments.** Velocity points for payments of the last 24 hours mean later payments in the run may be held or ask for step-up. The checks that need "passed the control under test" accept a payment that is accepted, signed, completed or held (`PENDING` with a call-back hold): the S\$150.00 payment over the MOBILE cap, the release of a call-back hold ("carries on"), the payment before the kill-switch approval, and the payment once the type is switched back on. The refusal checks for the WEB cap, the S\$30.00 limit and the pending raise fail on any other outcome.
7. **Tenant isolation** was not exercised: one tenant is seeded. Customer-to-customer isolation is checked for the repeat warning.
8. **Operator screens** do not exist in M2 (D-101); every bank-side step is a scripted API call.
9. **Environment.** The Docker VM only mounts the home folder, so the two bind mounts of `deploy/compose.yml` fail from a worktree under `/tmp`; run from a worktree under the home folder. The VM is shared: in two of five runs on 15 Dec the Keycloak container stopped part-way (exit 137, then exit 0) while the VM also hosted other sessions' containers, which made later checks fail with `504` and `401`. A rerun on the same build passed in full. The cause was not found; Keycloak has no restart policy in `deploy/compose.yml`, Owner: Phát (devops). Tracked as a #309 follow-up.
10. **A lowered customer limit stays lowered.** The customer cannot raise a limit for 24 hours, so section 3 (which lowers the SG_FAST limit to S$30.00) runs after section 6 and before section 7, and the script cannot be rerun on a used stack (`M2_REUSE=1`) without the earlier limit still in force.
11. **Money Lock (D-102)** is not exercised: the step-up unlock, the 48 h wait, cancelling an unlock and the alerts have no check in this script.

## How to run

```
tools/demo-m2.sh              # fresh stack, run every check, leave the stack up
M2_DOWN=1 tools/demo-m2.sh    # and bring the stack down at the end
```

Needs Docker with Compose v2, JDK 25, Maven, Node 22, curl, jq, openssl, python3. The script exits non-zero while any check fails. It takes 10 to 20 minutes: the edge allows five payments a minute, and the script waits when it answers `429`.

## Full output of the run

```

== 0. Fresh stack
      horus-digital-bank-core-acl-1 Up 38 seconds (healthy)
      horus-digital-bank-core-mock-1 Up 54 seconds (healthy)
      horus-digital-bank-customer-1 Up 38 seconds (healthy)
      horus-digital-bank-customer-bff-1 Up 16 seconds (healthy)
      horus-digital-bank-edge-gateway-1 Up 5 seconds (healthy)
      horus-digital-bank-fraud-mock-1 Up 54 seconds (healthy)
      horus-digital-bank-iam-1 Up 38 seconds (healthy)
      horus-digital-bank-kafka-1 Up 54 seconds (healthy)
      horus-digital-bank-keycloak-1 Up 54 seconds (healthy)
      horus-digital-bank-notify-mock-1 Up 54 seconds (healthy)
      horus-digital-bank-payment-hub-acl-1 Up 27 seconds (healthy)
      horus-digital-bank-payment-process-1 Up 16 seconds (healthy)
      horus-digital-bank-payments-1 Up 22 seconds (healthy)
      horus-digital-bank-payments-bff-1 Up 11 seconds (healthy)
      horus-digital-bank-postgres-1 Up 54 seconds (healthy)
      horus-digital-bank-redis-1 Up 54 seconds (healthy)
      horus-digital-bank-screening-mock-1 Up 54 seconds (healthy)
PASS: stack healthy, Satish signed in through the edge
      Everyday 100-200001-1, Savings 100-200002-9
PASS: S$1.00 to a saved payee reaches the end (screening reachable)
      pmt_01M9WFWR0P59C14PYPKW4PT2KH
PASS: own transfer S$1.00 between my two accounts
      pmt_01M9WFWWE0DWANN5TR1DBQK61K
PASS: the own-account transfer left an EXEMPT_OWN_ACCOUNT audit row (D-110)
      pmt_01M9WFWWE0DWANN5TR1DBQK61K
PASS: the exemption row cannot be changed (append-only)
      1
PASS: the payment to the saved payee left no exemption row
      only the own-account move is exempt
PASS: operator token carries the role payments-operator
      ["payments-operator"]
PASS: operator user op-maker can use the bank-caps API
      GET /api/v1/bank-limit-caps

== 1. Repeat-payment warning (#303, #482, #488)
PASS: the first S$43.21 to Rohan is sent
      pmt_01M9WFX0C7KJ329J2R9QD58N5W
PASS: the same payment again is warned, not sent
      pmt_01M9WFX3GQT8Q5YGGT5M2FWDV7 shows only the customer's own earlier payment, masked
PASS: answering 'send again' is delivered
      202
PASS: confirmed: the repeat is sent
      pmt_01M9WFX3GQT8Q5YGGT5M2FWDV7
PASS: answering 'don't send' is delivered
      202
PASS: declined: the repeat ends, nothing sent
      pmt_01M9WFX7R08WYD0WPCQY4B1BQG
PASS: an answer to a payment that is no longer waiting is refused
      409 PAYMENT_NOT_WAITING
PASS: another customer cannot read the repeat
      same as an unknown id

== 2. Bank caps by channel, four-eyes (#299, #481, D-108): the stricter cap wins
PASS: the proposer cannot approve their own cap
      nothing applies until a second person approves
PASS: no cap in force before approval
      GET /api/v1/bank-limit-caps
      caps in force: [{"channel":"ALL","daily":100000,"perPayment":50000},{"channel":"MOBILE","daily":100000,"perPayment":10000},{"channel":"WEB","daily":100000,"perPayment":20000}]
PASS: three caps in force after the second person approved
      3
PASS: S$250.00 to another bank on the web is refused by the WEB cap on SG_FAST
      pmt_01M9WFYPMBJ6E1A7DM79NVFR7P
PASS: S$150.00 passes: the MOBILE S$100.00 cap does not apply to the web
      pmt_01M9WFYQR0FK12EH66YP6KGHPG {"status":"PENDING","hold":true}

== 4. Call-back hold (#304, #486, D-105)
PASS: a payment to a mule-listed account is held for a call-back
      {"hold":{"callBackBy":"2026-12-16T00:18:53.472602Z","holdExpiresAt":"2026-12-16T09:18:53.472602Z","contact":{"phoneMasked":"+65 •••• 4567","bankName":"Harbour Bank"}},"reasonCode":null}
PASS: the customer read names no reason, score or signal
      false
      operator read: {"status":"HELD","score":100,"signals":["NEW_PAYEE","NEW_DEVICE","VELOCITY_ELEVATED","PAYEE_RISK_ELEVATED","PAYEE_RISK_HIGH","MULE_LISTED"]}
PASS: the operator sees the hold with its score
      200 HELD
PASS: the operator releases the hold
      200 RELEASED
PASS: after release the payment carries on past the hold
      pmt_01M9WFYS25KCAJ9WSXCG2D1J9D COMPLETED
PASS: a second payment is held
      pmt_01M9WFZ1EVRDPEEXPFZGG3W3HC
      (demo only: the hold's clock was moved 25 hours back in the payments database)
PASS: an unanswered hold is cancelled by expiry and the payment ends
      pmt_01M9WFZ1EVRDPEEXPFZGG3W3HC
PASS: the hold shows EXPIRED, decided by the system
      EXPIRED system:hold-expiry
PASS: a decision on an ended hold is refused
      409 CALLBACK_HOLD_STATE_CONFLICT
PASS: a service token cannot use the operator hold API
      403

== 5. Screening (#305, #487)
PASS: a true screening hit is refused
      pmt_01M9WFZ80Y8N6FJKHC2JZZJKQN; the customer is not told why
PASS: a possible hit waits for review: not sent, not rejected
      pmt_01M9WFZ93DX900QMCJ5BJV7DEY held for compliance review

== 6. Kill switch and operator block, maker-checker (#305, #487, D-101)
PASS: op-maker proposes switching SG_FAST_ACCOUNT off
      ksc_01M9WFZN6TKM0V0V49GEBEYYK4
PASS: the maker cannot approve their own change
      422 FOUR_EYES_REQUIRED
PASS: nothing changes before the second person approves
      pmt_01M9WFZNA18TSK5VM2GA7MC2QF
PASS: op-checker approves
      200 APPROVED
PASS: a payment of the switched-off type is refused
      pmt_01M9WFZPFCGVBZYPGQ62P9PRV4 This payment type is not available right now. Nothing was sent. Try another way to pay.
PASS: switching it back on needs the second person too
      200 APPROVED
PASS: the type works again
      pmt_01M9WFZQNDXM9MZ9KK9PRVRBG1
PASS: op-maker proposes a block of Satish
      blk_01M9WFZRSR4W6V3F34WFD42PS3
PASS: the maker cannot approve their own block
      FOUR_EYES_REQUIRED
PASS: op-checker approves the block
      APPROVED
PASS: a blocked customer's payment is refused
      pmt_01M9WG0PEHVM511TF8DF07NKAY
PASS: the block is lifted
      LIFTED
      audit kinds written: BANK_LIMIT_CAP, OPERATOR_BLOCK, PAYMENT_TYPE_SWITCH
PASS: every control change is in the audit trail
      true

== 3. Customer lower limits (#300, #484, D-104)
      limits before: [{"limit":null,"bankMaximum":100000}]
PASS: lowering my own FAST limit to S$30.00 applies at once
      200 3000
PASS: S$41.00 to another bank is refused by my own S$30.00 limit
      pmt_01M9WG0QTA1W4YJC1BY5TBAFFX {"daily":{"currency":"SGD","amountMinor":20000000},"usedToday":{"currency":"SGD","amountMinor":31246},"remaining":{"currency":"SGD","amountMinor":19968754}}
PASS: a limit above the bank maximum is refused
      no step-up asked, nothing changed
PASS: a raise to S$80.00 is accepted but waits
      pendingEffectiveAt 2026-12-16T09:19:58.631747Z
PASS: the raise starts later than now (24 h wait)
      2026-12-16T09:19:58.631747Z
PASS: S$50.00 is still refused while the raise waits (old limit holds)
      pmt_01M9WG0S7DJJ2A64HCP8A0TC24
PASS: cancelling the raise keeps the lower limit, no step-up
      200 3000,"none"

== 7. New-device cooling-off (#302, #483, D-104)
      switching the flag on from the profile: tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml > deploy/.env
PASS: a payment to a new payee in the cooling-off is refused
      pmt_01M9WG2JCAEV02JZ17MQJT0MAY Nothing was sent. Payments open again at the time shown.
PASS: it says when payments open again: about 12 hours from now (the regulatory floor)
      opensAt 2026-12-15T21:20:57.668442Z

== Result: 55 PASS, 0 FAIL
```
