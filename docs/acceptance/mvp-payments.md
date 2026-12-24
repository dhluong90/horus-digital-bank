# MVP payments acceptance record: M1 to M6 and AT-01 to AT-26 (#344)

Run of 24 Dec 2026, 10:03 to 12:00 (Singapore time). It replaces the record of 23 Dec. All 26 cases were run again on this tree. Nothing is carried over from the earlier run.

| Item | Value |
|---|---|
| Tested `main` | `9c79c1f559c3377b0a89ad443656800998e346a0` |
| Tested tree | `da7a5820a4e508eef072ad45174ca4999f2076c1` (that `main` merged into this branch, which adds only `docs/acceptance/`) |
| Stack | Images built from this tree, volumes dropped before R1, R2, R4 and R1b; R3 follows R2 on the same stack |
| Browser | Playwright 1.65.1, Chromium, against the real edge (`localhost:8080`), back office (`localhost:8083`) and Keycloak. Specs: `docs/acceptance/mvp-run/` |
| Screens | `docs/acceptance/mvp-screens/`: 1440x900, plus the "Sent" screen at 390x844 |

**Result: not accepted yet. 24 of 26 cases pass, 2 fail.**

- **AT-02 fails (#619):** the "Sent" screen does not show the bank reference. A fix (#620) reached `main` after the tested commit, so it is not tested here.
- **AT-13 fails (#622):** paying the bank's own card or loan is refused. No money moved.
- AT-01, AT-19 and AT-23, which failed or were incomplete on 23 Dec, now pass.
- The affected cases need one more run on a `main` that has both fixes.

## Build evidence

```
$ TESTCONTAINERS_RYUK_DISABLED=true tools/ci-local.sh origin/main
  PASS     java (1012s)
  PASS     mock-core (0s)
  PASS     mock-notify (0s)
  PASS     mock-screening (0s)
  PASS     mock-fraud (0s)
  PASS     compose (0s)
  PASS     contracts (20s)
  PASS     profile (0s)
RESULT: PASS
```

First attempt, no rerun. The gate does not run the demo scripts, so it does not see #622.

## How money was checked

Balances and entries were read from the simulated core before and after the payment, not from the screen. Amounts are in minor units.

| Payment | Paying account | Receiving account | Hub reference |
|---|---|---|---|
| AT-01 own transfer S$100.00 | Everyday 500000 to 490000, DEBIT 10000 | Savings 1000000 to 1010000, CREDIT 10000 | `HUB-20261224-000001`, same on both |
| AT-06 rohan pays satish S$5.00 by PayNow | Rohan Everyday 30000 to 29500, DEBIT 500 | Satish Everyday 467950 to 468450, CREDIT 500 | `HUB-20261224-000008`, same on both |
| AT-02 to DBS S$120.00 | Everyday 490000 to 478000, DEBIT 12000 | At another bank | `HUB-20261224-000002` |
| AT-09 to DBS S$3,000.00 | Everyday 468450 to 168450, DEBIT 300000 | At another bank | `HUB-20261224-000009` |
| AT-12 S$2,500.00, money locked | No entry, balance unchanged | No entry | None |
| AT-13 own card S$11.00, refused | 209250 before and after, no entry, nothing held | Not in the core | None |
| AT-13 own loan S$12.00, refused | 209250 before and after, no entry, nothing held | Not in the core | None |

For a payment to another bank the simulated core books only the debit; it has no settlement account to credit (ADR-0008, question 2, is open). So "debits equal credits" is proven only for payments inside the bank.

## AT-01 to AT-26

| Id | Case | Result | Evidence |
|---|---|---|---|
| AT-01 | Own transfer | Pass | "Moved S$100.00", "Everyday now S$4,900.00", "Savings now S$10,100.00". Both entries above. Screens `at01-*` |
| AT-02 | Pay another bank | **Fail** (#619) | S$120.00 to DBS is sent and booked. The rows are Time, Bank, Account, From: no "Bank reference". The app reads the payment once, about 100 ms before the reference is there. Screens `at02-2-sent`, `at02-4-no-bank-reference-row` |
| AT-03 | PayNow proxy, name check | Pass | Masked name before confirm, "Sent". `80000000`: "That number is not on PayNow", no way on. `demo-pay-proxy-qr.sh` (R1b): `OK: 1 proxy pmt_01MAK25MHS142BBF3771VHZ0ZH S$25.00 ... COMPLETED`. Screens `at03-*` |
| AT-04 | SGQR | Pass | Amount fixed by the code, "Sent". Script: `OK: 2 QR ... COMPLETED, status shows SGQR`, `OK: 3 QR amount mismatch ... REJECTED QR_AMOUNT_MISMATCH, nothing sent`. Screens `at04-*` |
| AT-05 | First payment to a new payee needs step-up | Pass | S$30.00 asks for the code, S$31.00 does not. Screens `at05-*` |
| AT-06 | PayNow registration | Pass | Satish links `91234567`; rohan sees the masked name and pays S$5.00, booked on both sides. After "Remove link": "That number is not on PayNow". Screens `at06-*` |
| AT-07 | Bank cap by four eyes | Pass | By hand in the back office: `op-maker` proposes S$200.00 for one payment and has no approve button, `op-checker` sees before and after and approves. Then S$250.00 is `REJECTED LIMIT_EXCEEDED`. Under a second approved cap (S$5,000.00 a day, S$200.00 for one payment) S$15.00 is `COMPLETED`; under the first one it was refused too, because the day's total was already over S$200.00. The Channel column shows All channels, Web and Mobile. `demo-m2.sh` section 2 passes. The refusal shows the customer wrong figures (#628), and the form has no channel choice (#606). Screens `at07-*` |
| AT-08 | Own lower limit | Pass | `demo-m2.sh` section 3 |
| AT-09 | Step-up and signing | Pass | S$3,000.00 approved on the sheet, "Sent". `demo-step-up.sh`: `OK: 1 confirmed ... COMPLETED`, `OK: 2 expired ... REJECTED STEP_UP_EXPIRED, nothing sent`. `OrderV2SignApiTest` in the gate run: 15 tests, 0 failures, including `aTokenSignedForOneAmountIsRefusedForAnOrderOfAnotherAmount`. Screens `at09-*` |
| AT-10 | Anti-scam | Pass | `demo-m2.sh` sections 1, 4 and 7 |
| AT-11 | Kill switch and screening | Pass | `demo-m2.sh` sections 5 and 6. In the app, with Satish blocked by two operators: "Nothing was sent", "This payment is paused", balance unchanged. Screen `at11-1-paused` |
| AT-12 | Money Lock | Pass | `demo-money-lock.sh`: `10 checks: 10 PASS, 0 FAIL`. App: "Some of your money is locked", Everyday S$4,990.00, Locked S$3,000.00, Available S$1,990.00. Screens `at12-*` |
| AT-13 | Bill payment | **Fail** (#622) | `demo-m3.sh`: `FAIL: 3 the bank's own card is paid as a biller`. Own card `pmt_01MAK2T8HF2ZNMVT7YXB3BV9Q2` and own loan `pmt_01MAK2TK17EYRZGEEQXXFXRPB6` both end `REJECTED CREDITOR_ACCOUNT_INVALID`. Their collection accounts `100-900001-0` and `100-900002-8` answer `404 CORE_ACCOUNT_NOT_FOUND`. The payer was never debited, so no refund was needed. The SINGTEL bill and the wrong-reference checks pass |
| AT-14 | Scheduled and recurring | Pass | `demo-m3.sh` checks 8 to 18 |
| AT-15 | GIRO / eDDA | Pass | `demo-m3.sh` checks 24 to 31. App: request of Harbour Life Insurance approved with step-up, "can collect up to S$300.00 each time". The first try answered "That did not go through. Nothing changed." right after other requests; the same steps passed after a 75 s wait (gap 4). Screens `at15-*` |
| AT-16 | Status always known | Pass | `demo-m4.sh` checks 2 to 5. `demo-m0.sh`: `OK: 3 lost ... COMPLETED by a status query after 26 s`. `demo-acl.sh`: `lost its push, the query says ACSC final=true` |
| AT-17 | Recall and return | Pass | `demo-m4.sh` checks 6 to 12 |
| AT-18 | Money received | Pass | Scene `inbound-credit`. App: "Money received, SGD 50.85", sender masked. Screens `at18-*` |
| AT-19 | Repair with four eyes | Pass | The checker cannot claim. The maker cannot send without a reason; the list reads "Choose a reason, The hub never received it, The hub refused it, The customer cancelled it, Released by operations". The maker has no approve button. The checker reads the change and the reason in words, and approves. `demo-m5.sh` checks 2 to 11 pass, including `10 nothing was sent to the hub again`. Screens `at19-*` |
| AT-20 | Search, trace and match | Pass | Search, trace, evidence file with a fingerprint, match screen. `demo-m5.sh` checks 12 to 25. Screens `at20-*` |
| AT-21 | Overseas | Pass | `demo-m6.sh`: all OK lines, including `CORRIDOR_CAP_EXCEEDED`, `409 CASE_CHANGED` and `FX_QUOTE_EXPIRED`. Scene `fx-expiry` passes |
| AT-22 | New type by configuration | Pass | R1b: S$500.00, S$400.00, S$490.00 and S$480.00 `COMPLETED`; S$600.00 `PER_PAYMENT_LIMIT_EXCEEDED`; S$470.00 `LIMIT_EXCEEDED`, "You have SGD 130.00 left today". Four debits in the core, 187000 in total. Profile check passes |
| AT-23 | Changed type by configuration | Pass | Scene `config-change`, checks 18 to 26: `21 the next payment follows the new version: refused LIMIT_EXCEEDED`, `22 ... pay-limits version 2`, `24 the original pay-limits is back in force` |
| AT-24 | Fault: no hub answer | Pass | Scene `no-answer` |
| AT-25 | Fault: hub reject | Pass | Scene `hub-reject` |
| AT-26 | Fault: return after settle | Pass | Scene `return-after-settle`: DEBIT 100395, then RETURN CREDIT 100395. App alert: "It came back", SGD 1,003.95 |

**The "Sent" screen at 390 px.** With a bank reference present, the row stays on one line, does not overlap and does not scroll sideways (`390x844-at02-3-bank-reference-read-delayed`). Because of #619 the row does not appear by itself, so this one test holds the app's read back by 400 ms. It proves the layout only.

## What was run more than once

| Case | First try | Why, and what changed |
|---|---|---|
| R1 customer spec | 6 of 7 failed | The spec took the progress step "Sent" for the receipt and read the books too early, and AT-05 met the name-check limit. The spec now waits for the receipt's "Done" button. No expected amount or text was relaxed. Rerun on a fresh stack: all pass except AT-02 |
| AT-07 by hand | No cap was proposed | The spec read the form during a page load. It now waits for the form |
| AT-15 in the app | Failed twice | First, `scene config-change` had reset the mandates. Second, the approval was refused (gap 4). The third try passed |
| AT-03, AT-04, AT-22 scripts | Failed in R1 | Order of the script (gap 3). Passed in R1b |

## M1 to M6

| Milestone | Scripts on the local stack | Verdict |
|---|---|---|
| M1 #298 | There is no `tools/demo-m1.sh`. `demo-m0.sh` 4 OK, `demo-pay-proxy-qr.sh` 3 OK, `demo-step-up.sh` 2 OK (R1b) | **Not met:** AT-02 fails |
| M2 #309 | `demo-m2.sh`: `55 PASS, 0 FAIL`. `demo-money-lock.sh`: `10 PASS, 0 FAIL` | Scripts pass |
| M3 #317 | `demo-m3.sh`: `31 checks: 30 PASS, 1 FAIL` | **Not met:** #622 |
| M4 #325 | `demo-m4.sh`: `17 checks: 17 PASS, 0 FAIL` | Scripts pass |
| M5 #332 | `demo-m5.sh`: `25 checks: 25 PASS, 0 FAIL` | Scripts pass |
| M6 #339 | `demo-m6.sh`: 7 OK lines, no failure | Scripts pass |

- **Scenes:** `tools/demo-payments.sh scene all` gives `26 checks: 26 PASS, 0 FAIL`.
- **Hosted demo job:** it fails on `main` with the same `demo-m3` check 3 (run 51487447874, `main` at `75335dab`). So no milestone meets its "passes in the CI demo job" criterion yet.

## Earlier issues checked on this tree

| Issue | Result |
|---|---|
| #591 own transfer credits Savings | Fixed (AT-01) |
| #592 release needs a reason | Fixed (AT-19) |
| #594 caps show their channel | Fixed (AT-07) |
| #595 AT-23 expected code | Fixed (26 of 26) |
| #597 bank reference on the receipt | The API returns it. The screen still misses it (#619) |
| #555 `demo-m2.sh` leaves limits lowered | Still open: `demo-step-up.sh` after it answers `FAIL: no step-up challenge` |

## Defects found by this run

| Issue | What | Case |
|---|---|---|
| #619 | Receipt: bank reference missing after sending. Closed by #620 after the tested commit; to be tested again | AT-02 fails |
| #622 | Own card and own loan bills are refused | AT-13 fails |
| #628 | A bank cap refusal shows the wrong limit: S$210.00 refused, then "Send S$198,615 now" is offered | AT-07, wording |

## Known gaps

1. **Isolation between banks** was not tried on the stack: only `bank-a` is seeded. `demo-m2.sh` shows that another customer cannot read a payment.
2. **Day rollover** was not run: no reset of the daily limit at midnight.
3. **Order of `SCRIPT.md` R1.** On one stack, Everyday runs out of money before AT-22 step 5, and `demo-pay-proxy-qr.sh` stops at the repeat warning when AT-03 was done by hand first. Both passed on a fresh stack (R1b).
4. **AT-15 first try.** The HTTP answer of the refused approval was not recorded. A rate limit is likely, not proven.
5. **After `demo-m6.sh`** the hub clock is two days ahead, and `tools/smoke.sh` then ends `FAIL: transfer did not complete`. The demo script says m6 must run last for this reason. `smoke.sh` passes on a clean stack: `SMOKE PASSED`.
6. **AT-17 receipt of a returned payment** was checked by script; its screen was not captured.
7. **Performance** was not measured.

The second match run for the same day, noted on 23 Dec, is seed data (`mrn_01JD0000000000000000SEED01`), not a defect.

## How to replay

```
make demo
tools/demo-payments.sh reset      # R1: customer spec RUN=R1, back-office spec RUN=R1
tools/demo-payments.sh reset      # R1b: demo-pay-proxy-qr.sh, 90 s, demo-step-up.sh, 90 s, the AT-22 steps of SCRIPT.md
                                  #      then scene edda-request, 75 s, customer RUN=R4-giro; back office RUN=R2b, customer RUN=R2c
tools/demo-payments.sh reset      # R2: demo-money-lock.sh, customer RUN=R2; block Satish (demo-m2.sh section 6), customer RUN=R2b
tools/demo-m2.sh                  # R3: back office RUN=R3
tools/demo-payments.sh reset      # R4: scene all, customer RUN=R4, demo-m0, demo-acl, demo-m3, demo-m4, demo-m5, back office RUN=R4, demo-m6
docker compose -f deploy/compose.yml down -v
```

Copy the specs into `channels/customer-web/e2e/` once the stack is up, and remove them before the next reset. Run `E2E_BASE_URL=http://localhost:8080 RUN=R1 SPACE=80000 npx playwright test e2e/customer.spec.ts --project=phone`. Use `http://localhost:8083` for `backoffice.spec.ts`; `CAP_DAILY=5000` sets the cap of AT-07. Leave 60 to 90 s between runs: the edge allows 10 commands a minute per customer.
