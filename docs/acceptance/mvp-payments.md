# MVP payments acceptance record: M1 to M6 and AT-01 to AT-26 (#344)

Run of 23 Dec 2026 (UTC 09:20 to 11:30) by the QA engineer. It is one consolidated run on one image build, with a volume reset (`tools/demo-payments.sh reset`, which is `down -v` then up) before each run, as `demos/payments/SCRIPT.md` orders. `tools/demo-m2.sh` brings its own fresh stack (`down -v`, build, up) by design.

| Item | Value |
|---|---|
| Tested tree | `c2e85f6029bc8e50d9d8de326f652607b5d2afa0`: `main` at `2a703b03` merged with the head of PR #588 (`0fc2c40e`), the tree `main` will have once #588 merges |
| Local CI | `TESTCONTAINERS_RYUK_DISABLED=true tools/ci-local.sh origin/main` |
| Stack | `make demo` from clean volumes, then `tools/demo-payments.sh reset` before R1, R1b, R2 and R4 |
| Browser | Playwright 1.65.1, Chromium, 1440x900 and 1440x1200, against the real edge (`localhost:8080`) and back office (`localhost:8083`) with real Keycloak. Specs: `docs/acceptance/mvp-run/` |
| Screens | `docs/acceptance/mvp-screens/` (66 PNG, both viewports) |

**Result.**
- AT-01 to AT-26: 22 pass, 1 pass with a script defect (AT-23), 3 fail (AT-01, AT-02, AT-19).
- Eight issues filed: #591 to #597, plus #593 on CI.
- M1 to M6: every milestone script passes on the local stack. No milestone meets its "passes in the CI demo job" criterion, because that job fails on `main` (#593).

## Build evidence

```
$ TESTCONTAINERS_RYUK_DISABLED=true tools/ci-local.sh origin/main
== CI summary
  PASS     java (1058s)
  PASS     mock-core (0s)
  PASS     mock-notify (0s)
  PASS     mock-screening (0s)
  PASS     mock-fraud (0s)
  PASS     compose (1s)
  PASS     contracts (21s)
  PASS     profile (2s)
RESULT: PASS
```
First attempt, no rerun (the known flake #584 did not appear). `make demo`: `SMOKE PASSED`. Each `tools/demo-payments.sh reset`: `== 4 checks: 4 PASS, 0 FAIL`, `RESULT: PASS`.

## AT-01 to AT-26

| Id | Case | Result | Evidence |
|---|---|---|---|
| AT-01 | Own transfer | **Fail** (#591) | UI: review "You are moving S$100.00", receipt "Moved S$100.00 to Savings ••• 0002", "Everyday now S$4,900.00", **"Savings now S$10,000.00"**. `GET /v1/accounts`: Everyday `490000`, Savings `1000000`. The Savings activity is empty. The order settled (`pmt_01MAH5WHKYGD6AZD0QVBG0DC5F`, `INTERNAL_TRANSFER`, `SETTLED`, DEBIT `ENT-000001`). Screens `at01-1-home`, `at01-2-review` |
| AT-02 | Pay another bank | **Fail** (#597) | S$120.00 to DBS `0123456789` settled (`pmt_01MAH5YN45PZHS2ACK5M05QJZY` `COMPLETED`, `SG_FAST_ACCOUNT`). The receipt has no hub reference (rows Time, Bank, Account, From). The customer read has no reference field either. Screen `at02-2-sent-no-hub-reference` |
| AT-03 | PayNow proxy, name check | Pass | UI: `T** W** M***` shown before confirm, "Sent". `80000000`: "That number is not on PayNow", no way on. `tools/demo-pay-proxy-qr.sh`: `OK: 1 proxy pmt_01MAH85RV7B554RFC7WRSA7RGS S$25.00 to the PayNow mobile number, COMPLETED`. Screens `at03-1-name`, `at03-2-sent`, `at03-3-unknown` |
| AT-04 | SGQR | Pass | UI: Kopi Corner, "The code sets this amount.", "Sent", no save-as-payee. Script: `OK: 2 QR pmt_01MAH85W1GVQ52CRYNT6E1GSKC ... COMPLETED, status shows SGQR`, `OK: 3 QR amount mismatch pmt_01MAH85Z7T1VMR3AGEYTG1FYSC REJECTED QR_AMOUNT_MISMATCH, nothing sent`. Screens `at04-1-merchant`, `at04-2-sent` |
| AT-05 | First payment to a new payee needs step-up | Pass | UI: payee "Rohan at DBS" saved with step-up. S$30.00: review "New payee", "Confirm it's you", "Sent". S$31.00: "Sent", no step-up. Screens `at05-1-saved`, `at05-2-newpayee-review`, `at05-3-second-sent` |
| AT-06 | PayNow registration | Pass | UI with Satish's own mobile `91234567`: "PayNow is linked"; rohan's check finds the name. "Remove link" leaves "Nothing linked yet." Then rohan's lookup gives `422 PROXY_NOT_FOUND` "This is not registered with PayNow." SCRIPT.md's `81110001` is refused "This is not your number" (#596). Screens `at06-0-not-your-number`, `at06-1-linked`, `at06-2-rohan-sees-name`, `at06-3-removed` |
| AT-07 | Bank cap by four eyes | Pass | `tools/demo-m2.sh` section 2, within `== Result: 55 PASS, 0 FAIL`. Back office: Limits and Approvals screens. The cap rows do not name their channel (#594). Screens `at07-1-limits`, `at07-2-approvals` |
| AT-08 | Own lower limit | Pass | `tools/demo-m2.sh` section 3 (in the 55 PASS) |
| AT-09 | Step-up and signing | Pass | UI: S$3,000.00, sheet "Approve this payment", "Your approval covers these details.", no word about scam or risk, "Sent". `tools/demo-step-up.sh`: `OK: 1 confirmed pmt_01MAH88RBPNPQ5WBFT9QV0FZV6 S$1,000.00 signed with Face ID and sent, COMPLETED`, `OK: 2 expired pmt_01MAH88XQGJZZ1BHX0APCASR7Y not confirmed in time, REJECTED STEP_UP_EXPIRED, nothing sent`. `mvn -pl services/payments test -Dtest='OrderV2SignApiTest#aTokenSignedForOneAmountIsRefusedForAnOrderOfAnotherAmount'`: `tests="1" errors="0" skipped="0" failures="0"`. Screens `at09-1-approve-sheet`, `at09-2-sent` |
| AT-10 | Anti-scam | Pass | `tools/demo-m2.sh` sections 7, 1, 4. Last line of section 7: `PASS: it says when payments open again: about 12 hours from now (the regulatory floor)` |
| AT-11 | Kill switch and screening | Pass | `tools/demo-m2.sh` sections 5 and 6. The app's "This payment is paused" screen was not captured in this run (gap 3) |
| AT-12 | Money Lock | Pass | `tools/demo-money-lock.sh`: `== 10 checks: 10 PASS, 0 FAIL`, lock `201 LOCKED` S$3,000.00, available `200000`, `REJECTED FUNDS_LOCKED` with the locked-money wording, `422 STEP_UP_REQUIRED`, `UNLOCKING` with a 48 h wait. Real browser, own transfer S$2,500.00: "Nothing was sent", **"Some of your money is locked"**, "Locked money cannot be sent.", Everyday S$4,990.00, Locked S$3,000.00, Available S$1,990.00, buttons "Change amount" and "Open Money Lock". Screens `at12-1-home`, `at12-2-moneylock-unlocking`, `at12-3-refusal-money-locked` |
| AT-13 | Bill payment | Pass | `tools/demo-m3.sh` checks 1 to 7 (SINGTEL paid, OWN-CARD paid, wrong reference refused in plain words, `REJECTED`, never `PENDING`), within `== 31 checks: 31 PASS, 0 FAIL` |
| AT-14 | Scheduled and recurring | Pass | `tools/demo-m3.sh`: `PASS: 9 the Saturday date moved to the next business day`, `PASS: 10 the SG_FAST cap is lowered to S$30.00 by maker and checker`, `PASS: 11 the S$60.00 order ran on its day and was refused by the lower cap`; the plan checks pass |
| AT-15 | GIRO / eDDA | Pass | `tools/demo-m3.sh` eDDA checks; scene `edda-request`: `PASS: 14 the request reaches Satish as PENDING_APPROVAL` |
| AT-16 | Status always known | Pass | `tools/demo-m4.sh` checks 1 and 2 (`== 17 checks: 17 PASS, 0 FAIL`). `tools/demo-m0.sh`: `OK: 3 lost pmt_01MAH9XR8E19VDSEF5V2SCKWYN COMPLETED by a status query after 27 s, hub ACSC`. `tools/demo-acl.sh`: `OK: E2EDEMO1798024720C lost its push, the query says ACSC final=true` |
| AT-17 | Recall and return | Pass | `tools/demo-m4.sh` checks 3 to 7 (in the 17 PASS) |
| AT-18 | Money received | Pass | Scene `inbound-credit`: `PASS: 10 the hub accepts the credit advice`, `PASS: 11 Satish is alerted once`, `PASS: 12 the same hub message again adds no second alert`. UI: "+S$125.00 Money in", sender masked. Screens `at18-1-alerts`, `at18-2-activity` |
| AT-19 | Repair with four eyes | **Fail in the UI** (#592), pass on the API | UI: the checker sees the S$250.00 seed case with no claim button. The maker claims it and checks the hub (NOT_FOUND). "Resolve as failed" is refused, correctly: "Hub evidence required". **"Release the money" cannot be sent**: "Validation failed reasonCode must be one of [...]". API: `tools/demo-m5.sh` checks 1 to 11, including `PASS: 7 the maker cannot approve their own preparation 403` and `PASS: 11 the audit holds the maker's steps and the checker's approval, by two users`. Screens `at19-1-repair-queue-checker`, `at19-2-checker-no-claim`, `at19-3-maker-prepared` |
| AT-20 | Search, trace and match | Pass | UI: search by `pmt_01JD0000000000000000SEED01`, trace, evidence export with a reason and fingerprint. `tools/demo-m5.sh` checks 12 to 25 (`== 25 checks: 25 PASS, 0 FAIL`). Match screen: 10 matched, 1 status differs, 11 missing on one side, a planted mismatch with "Open the repair case". A partial reference finds nothing (#596). Screens `at20-1-search` to `at20-5-match-item` |
| AT-21 | Overseas | Pass | `tools/demo-m6.sh`: fees for OUR, SHA and BEN; `CORRIDOR_CAP_EXCEEDED`; `409 CASE_CHANGED`; `REJECTED FX_QUOTE_EXPIRED: The rate has run out...`; `SENT > AT_INTERMEDIARY > CREDITED`. Scene `fx-expiry`: `PASS: 16`, `PASS: 17` |
| AT-22 | New type by configuration | Pass | Methods list ends `{"type":"FAMILY_ALLOWANCE","available":true}`; `Profile check passed`; one `profile.applied.v1` (version 6, sha256 `e79f10ba...904b`). S$500.00 `COMPLETED` `channelType FAMILY_ALLOWANCE`; S$600.00 `REJECTED PER_PAYMENT_LIMIT_EXCEEDED`; S$400.00, S$490.00, S$480.00 `COMPLETED`; S$470.00 `REJECTED LIMIT_EXCEEDED` "...daily limit of SGD 2,000.00 ... You have SGD 130.00 left today. No money moved." |
| AT-23 | Changed type by configuration | Pass, with a script defect (#595) | Scene `config-change`: 25 PASS, 1 FAIL. Version 2 of pay-limits, made by maker and checker, decided the next payment (`PASS: 22 ... pay-limits version 2`). It refused with `PER_PAYMENT_LIMIT_EXCEEDED`, because the scene lowers both limits, so check 21's `LIMIT_EXCEEDED` is out of date. The restore passes (`PASS: 24`, `PASS: 25`, `PASS: 26`). The "new wording" is not proven: the refusal uses the fixed per-payment text |
| AT-24 | Fault: no hub answer | Pass | Scene `no-answer`: `PASS: 2 the customer is not told it was sent`, `PASS: 3 the payment lands in the repair queue` |
| AT-25 | Fault: hub reject | Pass | Scene `hub-reject`: `PASS: 5 the customer sees the payment rejected` |
| AT-26 | Fault: return after settle | Pass | Scene `return-after-settle`: `PASS: 7 one RETURN entry is booked`, `PASS: 8 the customer is alerted once: PAYMENT_RETURNED`, `PASS: 9 the receipt reads the returned state in words` |

## M1 to M6

| Milestone | Script on the local stack | CI demo job | Verdict |
|---|---|---|---|
| M1 #298 | There is no `tools/demo-m1.sh` on `main`. `tools/demo-m0.sh` 4 OK, `demo-pay-proxy-qr.sh` 3 OK, `demo-step-up.sh` 2 OK, plus AT-01 to AT-06 and AT-09 above. The criterion "a profile diff is the only difference between the three types" is not shown as a diff; AT-22 shows a type added by profile | Fails (#593) | **Not met**: AT-01 (#591) and AT-02 (#597) fail, no `demo-m1.sh`, CI red |
| M2 #309 | `tools/demo-m2.sh`: `== Result: 55 PASS, 0 FAIL`. Money Lock: `demo-money-lock.sh` 10 of 10 | `demo-m2` is not in `DEMO_SCRIPTS`; the job fails (#593) | Scenes pass locally; the CI criterion is not met |
| M3 #317 | `tools/demo-m3.sh`: 31 of 31 | In `DEMO_SCRIPTS`; the job fails (#593) | Scenes pass locally; the CI criterion is not met |
| M4 #325 | `tools/demo-m4.sh`: 17 of 17 | Same | Scenes pass locally; the CI criterion is not met |
| M5 #332 | `tools/demo-m5.sh`: 25 of 25. The back-office repair release fails (#592) | Same | Scenes pass locally; the UI repair is not met; the CI criterion is not met |
| M6 #339 | `tools/demo-m6.sh`: PASS (6 OK lines) | Only in the nightly `full` run; it fails (#593) | Scenes pass locally; the CI criterion is not met |

`tools/demo-payments.sh suite`: `demo-m3 PASS`, `demo-m4 PASS`, `demo-m5 PASS`, `demo-m6 PASS`, `SUITE RESULT: PASS`. The seven scenes (`scene all`) give `== 26 checks: 25 PASS, 1 FAIL` (#595). So a `full` run on this tree ends `RESULT: FAIL` until #595 is fixed.

## Earlier issues checked on this tree

| Issue | Check | Result |
|---|---|---|
| #442, #451 NAME_MISMATCH | Hub scripted `REJECT_AT_SUBMIT` with `BE01` on a waiting S$1,004.xx `SG_FAST_ACCOUNT`, then signed (the `hub-reject` scene with the code changed) | `PASS: 2 the customer sees NAME_MISMATCH`: `{"status":"REJECTED","reasonCode":"NAME_MISMATCH","reasonMessage":"The name does not match the account. No money moved. Check the name and try again."}` (`pmt_01MAH8T6NMDCK02WQMXPJTDNXQ`). The BFF contract lists `NAME_MISMATCH`. **Done on `main`**; both can be closed by their owner |
| #555 demo-m2 restores limits | `tools/demo-step-up.sh` 90 s after `tools/demo-m2.sh`, with no reset | `FAIL: no step-up challenge`. The cleanup trap restores `deploy/.env` and payment-process, not the lowered limits. **Still open** |
| #200 multi-bank demo D1 to D5 | Of on-us, PayNow/FAST, unknown/repair, maker-checker and bank-b, the first four are covered by R1 to R4 | `profiles/` holds only `bank-a` and `schema`; no script runs a bank-b. **Partly done: bank-b missing** |
| #454 M1 record | Its rows 1 to 21 are re-run above where they map to an AT case | That PR is still open and its record is dated 14 Dec. This record supersedes it for the MVP verdict |

## Defects and follow-ups filed in this run

| Issue | What |
|---|---|
| #591 | Own transfer never credits Savings (AT-01) |
| #592 | Back office: release repair fails without a reason code (AT-19, UI) |
| #593 | CI demo workflow fails on `main`, payments unhealthy (every M-issue's CI criterion) |
| #594 | Back office: bank caps show no channel (AT-07, readability) |
| #595 | AT-23 scene expects the wrong limit code (`full` ends FAIL) |
| #596 | `demos/payments/SCRIPT.md` steps out of date (AT-02, AT-06, step-up sheet, AT-12 wording, AT-19, AT-20 search, pace) |
| #597 | Receipt shows no hub reference (AT-02) |

## Known gaps

1. **Cross-tenant isolation** was not exercised: one tenant (`bank-a`) is seeded. Isolation between customers within the tenant is covered by `demo-m2` (another customer reads `404`) and the earlier M1 record.
2. **Day rollover** was not run: no daily limit reset at `resetsAt` and no business-date change. Scheduled payments are shown by moving the execution date (the `demo-m3` header says so).
3. **The AT-11 "This payment is paused" screen** and the AT-15 "approved with a limit" screen were not captured in the browser; terminal checks cover the behaviour.
4. **AT-07 by hand in the UI.** A cap was not proposed and approved by hand in the back office in this run; `demo-m2` does it through the operator API, and the screens show the result.
5. **Rate limit during the run.** The edge's per-caller limits (commands and name checks) caused `429` on several runs. Those were repeated after the window; none is counted as a product failure. `demo-pay-proxy-qr.sh` and `demo-step-up.sh` were rerun on a fresh reset (R1b) because the first R1 attempts had drained Everyday and repeated the S$25.00 payee.
6. **Elapsed days per milestone** (the kill criterion of #298 and #344) are not recorded here; they belong to planning.
7. **Second match run of the day.** The match screen lists two "Wed 23 Dec" runs (17 orders and 2 orders) after `demo-m5`, while check 14 says a run is idempotent for the day. To look at with the M5 owner; not filed.

## How to replay

```
make demo
tools/demo-payments.sh reset                      # R1: customer screens and back-office screens (docs/acceptance/mvp-run/*.spec.ts)
tools/demo-payments.sh reset                      # R1b: then demo-pay-proxy-qr.sh, 90 s, demo-step-up.sh, 90 s, the AT-22 steps of SCRIPT.md
tools/demo-payments.sh reset && tools/demo-money-lock.sh   # R2, then RUN=R2 customer spec
tools/demo-m2.sh                                  # R3, then demo-step-up.sh without a reset (#555)
tools/demo-payments.sh reset && tools/demo-payments.sh scene all && tools/demo-m0.sh && tools/demo-acl.sh && tools/demo-payments.sh suite   # R4
docker compose -f deploy/compose.yml down -v
```
To run the browser specs, copy them into `channels/customer-web/e2e/` after the stack is up (`make demo-up` type-checks `e2e/`), then run `E2E_BASE_URL=http://localhost:8080 RUN=R1 npx playwright test e2e/<file> --project=phone`. Use `E2E_BASE_URL=http://localhost:8083` for the back-office spec. Remove them before the next reset.
