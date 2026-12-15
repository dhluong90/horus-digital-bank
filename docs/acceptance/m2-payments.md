# M2 acceptance record: Limits and Protection (#309)

Run of 15 Dec 2026 (UTC) by Tín (QA) against `main` at `5b87457` (customer-web #489 merged) plus this branch. Real stack from a clean state: `docker compose down -v`, every image rebuilt, volumes dropped, Keycloak recreated from the realm, then `tools/demo-m2.sh` end to end. Every customer call goes through the edge on `localhost:8080` with the session cookie of the user named (the payments BFF, then payment-process, payments, the hub and core simulators). Every bank-side call goes to the payments operator API, published on `127.0.0.1:8082` only for the run, with a token of `op-maker` or `op-checker` (authorisation code with PKCE) as D-101 describes.

**Result: 48 checks pass, 7 fail, 0 not run.** All 7 failures are product or configuration defects, not test faults; each is recorded on #309 with its evidence. The script works around D1 and D2 after it has recorded them as failures, so the later checks could run. D3, D4 and D5 are reported and not worked around.

## What the run shows

| Control (issue) | Check | Result |
|---|---|---|
| Repeat warning (#482, #488, #303) | The same S$43.21 to a saved payee is warned, not sent: `PENDING` with the customer's own earlier payment, payee masked `Rohan N***` | Pass |
| | "Send again" is delivered (`202`) and the repeat is sent (`COMPLETED`) | Pass |
| | "Don't send" ends the next repeat `REJECTED DUPLICATE_DECLINED`; a second answer is `409 PAYMENT_NOT_WAITING` | Pass |
| | Another customer reading the repeat gets `404` | Pass |
| Channel caps with four-eyes (#481, #299) | The proposer cannot approve their own cap (`422 FOUR_EYES_REQUIRED`); no cap applies before a second person approves; three caps (ALL, WEB, MOBILE) are in force after | Pass |
| | A S$250.00 payment on the web, caps on limit type `SG_FAST` | **Fail (D5)** |
| | The same caps on `INTERNAL_TRANSFER` (the type the rule set returns today): S$250.00 is refused, WEB S$200.00 beating ALL S$500.00; S$150.00 passes though over the MOBILE S$100.00 cap | Pass |
| Customer lower limits (#484, #300) | Lowering my FAST limit to S$30.00 applies at once; a limit above the bank maximum is `422 LIMIT_ABOVE_BANK_MAXIMUM` | Pass |
| | A raise to S$80.00 needs step-up, is accepted and waits (`pendingEffectiveAt` 24 h away); cancelling it keeps the lower limit with no step-up | Pass |
| | S$41.00 to another bank is refused by my S$30.00 limit; S$50.00 is still refused while the raise waits | **Fail x2 (D5)** |
| Call-back hold (#486, #304) | A payment to a mule-listed account is held: `PENDING` with `callBackBy` and `holdExpiresAt`; the customer read holds no reason, score or signal | Pass |
| | The operator reads the hold with its score, releases it, and the payment carries on (`COMPLETED`) | Pass |
| | A second hold, moved past its expiry in the payments database, is cancelled by the system (`EXPIRED`, `system:hold-expiry`); the payment ends `REJECTED HOLD_CANCELLED`; a later decision is `409 CALLBACK_HOLD_STATE_CONFLICT`; a service token gets `403` | Pass |
| Screening (#487, #305) | A true hit ends `REJECTED PAYMENT_BLOCKED` with no reason shown; a possible hit stays `PENDING`, held for review | Pass |
| Kill switch and operator block (#487, #305) | `op-maker` proposes SG_FAST_ACCOUNT off; the maker cannot approve (`422 FOUR_EYES_REQUIRED`); nothing changes until `op-checker` approves; then the payment is `REJECTED PAYMENT_TYPE_SUSPENDED`, "Nothing was sent"; switching back on needs both people too and payments work again | Pass |
| | Operator block of Satish: maker cannot approve their own, checker approves, payment `REJECTED PAYMENT_BLOCKED`, lift works; audit kinds `BANK_LIMIT_CAP`, `OPERATOR_BLOCK`, `PAYMENT_TYPE_SWITCH` are written | Pass |
| New-device cooling-off (#483, #302) | Flag switched on from the profile (`tools/apply-profile.sh --emit-env`): a payment to a new payee is `REJECTED COOLING_OFF_ACTIVE`, "Nothing was sent", and `opensAt` is 12 hours away (the regulatory floor) | Pass |

## Defects found

None is fixed here. Each is on #309 with its evidence.

| Id | Defect | Effect | Worked around in the demo |
|---|---|---|---|
| D1 | `deploy/compose.yml` gives `payment-process` no `SCREENING_URL`; the default is `localhost:9092` | Every payment on the compose stack ends `REJECTED PAYMENT_DECLINED` (screening fails closed), so `make demo` and `tools/smoke.sh` fail on `main` | Yes: a demo override sets it to `http://screening-mock:9092` |
| D2 | The realm defines no `roles` client scope, so the `payments-operator` token has no `realm_access`; the operator-session rule refuses it | Every operator call (kill switch, block, hold decisions, audit) is `403` on the real stack, though the unit tests pass with synthetic tokens | Yes: the script adds the `roles` scope through the Keycloak admin API |
| D3 | The operator users hold `payments:operator` but not `svc:payments.read` or `write`, which the bank-caps API needs | The bank caps cannot be proposed or approved by the two seeded operators D-101 names; the demo uses two service tokens with different subjects | No |
| D4 | An own-account transfer is screened with no counterparty name; the mock answers `400` and the stage fails closed | `OWN_TRANSFER` ends `REJECTED PAYMENT_DECLINED`; own transfers cannot be shown, and the cooling-off exemption for own transfers could not be checked | No |
| D5 | The `check-limit` step of `payment-order.bpmn` passes only `projectedDailyTotal` to the `pay-limits` rule set. `paymentType` and `channel` are not passed, so `LIM-DEFAULT` always matches (decision log: `masked_inputs` holds only `projectedDailyTotal`, `matched_rule_ids` is `["LIM-DEFAULT"]`) | Every payment is reserved as `INTERNAL_TRANSFER` with a S$3,000.00 daily limit. A customer's own `SG_FAST` limit and a bank cap on `SG_FAST` never apply to a pay-anyone payment, so the customer-visible effect of #300 and #299 is missing for pay-anyone and PayNow | No |

## Known gaps

These are not covered by the pass count.

1. **Screens 19, 26 and 27 and the masked phone on screen 25** are still in progress and were not checked.
2. **Raise wait elapsing.** The 24 hour wait before a raise starts (and the apply job) was shown to be set, not to elapse. Business-date rollover was not exercised.
3. **Hold expiry uses a database clock move.** `hold_expires_at` is moved 25 hours back in `payments.pay_callback_hold` (the profile expiry is at least one hour); the sweep then cancels it. The sweep and the process reacting to it are real; the passing of time is not.
4. **MOBILE channel.** The edge signs customers in as the web client, so only WEB is exercised. The MOBILE cap is shown not to apply to a web payment; a mobile payment is not run.
5. **New-device cooling-off with a real device.** The realm has no `device_id` mapper, so every device counts as bound now and the check fails closed. The 12 hour refusal is shown; the end of the period, a known older device and a re-activated token are not. The own-account exemption is blocked by D4. Cooling-off for adding a payee and raising a limit (D-104) is a named follow-up and is not tested.
6. **Scam scoring changes later payments.** Velocity points for payments of the last 24 hours mean later payments in the run may be held or ask for step-up. The checks that need "passed the control under test" accept a payment that is accepted, signed, completed or held.
7. **Tenant isolation** was not exercised: one tenant is seeded. Customer-to-customer isolation is checked for the repeat warning.
8. **Operator screens** do not exist in M2 (D-101); every bank-side step is a scripted API call.
9. **Environment.** The Docker VM on the build machine only mounts the home folder, so the two bind mounts of `deploy/compose.yml` (`postgres-init.sh`, the realm file) fail from a worktree under `/tmp`. The run was made from a copy under the home folder. Not a product defect.

## How to run

```
tools/demo-m2.sh              # fresh stack, run every check, leave the stack up
M2_DOWN=1 tools/demo-m2.sh    # and bring the stack down at the end
```

Needs Docker with Compose v2, JDK 25, Maven, Node 22, curl, jq, openssl, python3. The script exits non-zero while any check fails. It takes about 16 minutes: the edge allows five payments a minute, and the script waits when it answers `429`.

## Full output of the run

```

== 0. Fresh stack
PASS: stack healthy, Satish signed in through the edge
      Everyday 100-200001-1, Savings 100-200002-9
FAIL: S$1.00 to a saved payee reaches the end (D1)
      pmt_01M9W67QXR1BMQF0FSVGTYKP3Q REJECTED PAYMENT_DECLINED; screening transport/timeout failure for party=C-1001: org.springframework.web.client.ResourceAccessException: I/O error on PO
      workaround: SCREENING_URL=http://screening-mock:9092 for payment-process (demo override only; the product fix is a follow-up)
PASS: S$1.00 to a saved payee after the workaround
      pmt_01M9W68FN9C4EY0KABJME1D2BS
FAIL: own transfer S$1.00 between my two accounts (D4)
      pmt_01M9W68JVF0WC64VZT68C7Z8XD REJECTED PAYMENT_DECLINED; screening HTTP error status=400 for party=C-1001: 400 Bad Request: \"{\
FAIL: operator token carries the role payments-operator (D2)
      realm_access is null; GET /api/v1/kill-switches answers 403
      workaround: add the built-in-style 'roles' client scope (realm roles mapper) to the payments-operator client through the admin API
PASS: operator call after the workaround
      GET /api/v1/kill-switches
FAIL: operator user op-maker can use the bank-caps API (D3)
      GET /api/v1/bank-limit-caps answers 403 with the operator token (needs svc:payments.read); the demo proposes and approves caps with two service tokens with different subjects instead

== 1. Repeat-payment warning (#303, #482, #488)
PASS: the first S$43.21 to Rohan is sent
      pmt_01M9W68N0MEYD4KGVCN9ZJGE54
PASS: the same payment again is warned, not sent
      pmt_01M9W68S7BXZVJFW7FYSQKMPN9 shows only the customer's own earlier payment, masked
PASS: answering 'send again' is delivered
      202
PASS: confirmed: the repeat is sent
      pmt_01M9W68S7BXZVJFW7FYSQKMPN9
PASS: answering 'don't send' is delivered
      202
PASS: declined: the repeat ends, nothing sent
      pmt_01M9W68XE5T5RSYCMWAXKQMNG1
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
FAIL: S$250.00 to another bank on the web is refused by the WEB cap on SG_FAST (D5)
      pmt_01M9W69XQ2V8ER821KBHFMC9WD ACCEPTED; the daily limit was reserved under limit type INTERNAL_TRANSFER, not SG_FAST, so no SG_FAST cap or customer limit sees it
PASS: same payment with the caps on INTERNAL_TRANSFER: WEB S$200.00 beats ALL S$500.00
      pmt_01M9W69Z7D9H23NQDXDACB3R7B This payment is over your limit. No money moved. Lower the amount or change your limit in Settings.
PASS: S$150.00 passes: the MOBILE S$100.00 cap does not apply to the web
      pmt_01M9W6A0A9JA7TBYNG2D2DRJKP {"status":"PENDING","hold":true}

== 3. Customer lower limits (#300, #484, D-104)
      limits before: [{"limit":null,"bankMaximum":100000}]
PASS: lowering my own FAST limit to S$30.00 applies at once
      200 3000
FAIL: S$41.00 to another bank is refused by my own S$30.00 limit (D5)
      pmt_01M9W6A1HM8MMNX68M2XWF4MPE ACCEPTED; reserved under limit type INTERNAL_TRANSFER, so the SG_FAST limit does not see it
PASS: a limit above the bank maximum is refused
      no step-up asked, nothing changed
PASS: a raise to S$80.00 is accepted but waits
      pendingEffectiveAt 2026-12-16T06:31:17.878536Z
PASS: the raise starts later than now (24 h wait)
      2026-12-16T06:31:17.878536Z
FAIL: S$50.00 is still refused while the raise waits (D5)
      pmt_01M9W6BXNV58BG9NDZW02F7T6N ACCEPTED; reserved under limit type INTERNAL_TRANSFER
PASS: cancelling the raise keeps the lower limit, no step-up
      200 3000,"none"

== 4. Call-back hold (#304, #486, D-105)
PASS: a payment to a mule-listed account is held for a call-back
      {"hold":{"callBackBy":"2026-12-15T10:31:20.030714Z","holdExpiresAt":"2026-12-16T06:31:20.030714Z"},"reasonCode":null}
PASS: the customer read names no reason, score or signal
      false
      operator read: {"status":"HELD","score":100,"signals":["NEW_PAYEE","NEW_DEVICE","VELOCITY_ELEVATED","VELOCITY_BURST","PAYEE_RISK_ELEVATED","PAYEE_RISK_HIGH","MULE_LISTED"]}
PASS: the operator sees the hold with its score
      200 HELD
PASS: the operator releases the hold
      200 RELEASED
PASS: after release the payment carries on past the hold
      pmt_01M9W6BZ8DE69R2CNQCYQ6PZGY COMPLETED
PASS: a second payment is held
      pmt_01M9W6C7KPSNPG2EZSGCY67WD2
      (demo only: the hold's clock was moved 25 hours back in the payments database)
PASS: an unanswered hold is cancelled by expiry and the payment ends
      pmt_01M9W6C7KPSNPG2EZSGCY67WD2
PASS: the hold shows EXPIRED, decided by the system
      EXPIRED system:hold-expiry
PASS: a decision on an ended hold is refused
      409 CALLBACK_HOLD_STATE_CONFLICT
PASS: a service token cannot use the operator hold API
      403

== 5. Screening (#305, #487)
PASS: a true screening hit is refused
      pmt_01M9W6CE21JFH1MAAVR727WZDW; the customer is not told why
PASS: a possible hit waits for review: not sent, not rejected
      pmt_01M9W6CF62B6Y4M6VRS51KRW3F held for compliance review

== 6. Kill switch and operator block, maker-checker (#305, #487, D-101)
PASS: op-maker proposes switching SG_FAST_ACCOUNT off
      ksc_01M9W6CV635VS9YKNREQ0DGT7J
PASS: the maker cannot approve their own change
      422 FOUR_EYES_REQUIRED
PASS: nothing changes before the second person approves
      pmt_01M9W6CV8B0PV971A1CW84BAFH
PASS: op-checker approves
      200 APPROVED
PASS: a payment of the switched-off type is refused
      pmt_01M9W6CWCJ6Q23HXR1R931HPTB This payment type is not available right now. Nothing was sent. Try another way to pay.
PASS: switching it back on needs the second person too
      200 APPROVED
PASS: the type works again
      pmt_01M9W6DV0CVSZ3EMMM419QDFRG
PASS: op-maker proposes a block of Satish
      blk_01M9W6DW8XZ9D9CM9MGJPNNH1S
PASS: the maker cannot approve their own block
      FOUR_EYES_REQUIRED
PASS: op-checker approves the block
      APPROVED
PASS: a blocked customer's payment is refused
      pmt_01M9W6DWGY2X9W7VC1WG6XW3ED
PASS: the block is lifted
      LIFTED
      audit kinds written: BANK_LIMIT_CAP, OPERATOR_BLOCK, PAYMENT_TYPE_SWITCH
PASS: every control change is in the audit trail
      true

== 7. New-device cooling-off (#302, #483, D-104)
      switching the flag on from the profile: tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml > deploy/.env
PASS: a payment to a new payee in the cooling-off is refused
      pmt_01M9W6FSCJC9MHC9BWWYPDA535 Nothing was sent. Payments open again at the time shown.
PASS: it says when payments open again: about 12 hours from now (the regulatory floor)
      opensAt 2026-12-15T18:33:25.925904Z

== Result: 48 PASS, 7 FAIL
```
