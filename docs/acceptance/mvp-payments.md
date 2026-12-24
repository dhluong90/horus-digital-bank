# MVP payments acceptance record: M1 to M6 and AT-01 to AT-26 (#344)

Run of 24 Dec 2026, 15:11 to 18:07 (Singapore time). It replaces the record of the morning run on `9c79c1f5`.

**Result.** All 26 cases pass as `demos/payments/SCRIPT.md` writes them. **One control fails outside the script: limits do not hold for bills.** A limit on "Bill payment", set by the bank (AT-07) or by the customer (AT-08), is shown as in force and then not applied. Both cases pass for the types the script uses. See "Defect: limits on bills".

## What was tested

| Mark | `main` | Tested tree | What ran on it |
|---|---|---|---|
| **B** | `9be41e5954116b963933778e81b6a0e023f1ab37` | `f891306c6d9d2f3e34019b5d99288dd3ff56eca6` | The final run. Every result marked B |
| **A** | `c9c79f01b1f9314ffb206077bba2a9d2a6e29c05` | `649f072ecc0727a8909000fd4d86ff71985632dc` | An earlier run the same day, before #638. Its cases were repeated on B. No result rests on A alone |
| **G** | `e84ff9bd4ab209e6a3acc735da557c55f60d61c9` | Same content as B: `git diff e84ff9bd 9be41e59` is empty | The [gate of #638](https://github.com/dhluong90/horus-digital-bank/pull/638#issuecomment-8027270610): demo scripts, not repeated here |
| **H** | `9be41e59`, as B | As `main` | The hosted jobs `ci` (run 51549911769) and `demo` (run 51549911754), both success |

A tested tree is that `main` merged into this branch, which adds only `docs/acceptance/`. Images were built from the tree and volumes were dropped before each block. No row was inserted by hand and no seed was edited. The browser was Playwright 1.65.1 with Chromium, against the real edge (`localhost:8080`), the back office (`localhost:8083`) and Keycloak. Screens are in `mvp-screens/`: 1440x900, and 390x844 for the receipt and the refusals.

## What changed since the morning record

| Case | Before | Now |
|---|---|---|
| AT-02 | Fail (#619) | Pass. The receipt shows the bank reference by itself |
| AT-13 | Fail (#622) | Pass. Own card, own loan and SP Services are paid, and both balances move |
| AT-07 | Pass, with wrong figures on the refusal (#628) | Pass. The refusal names the S$200 limit and offers S$200. New: fails for bills |
| AT-08 | Pass by script | Pass, now also in the app. New: fails for bills |
| AT-15 | Pass, first try refused, cause not known | Pass. Cause found: the edge limit of 10 commands a minute |

## Defect: limits on bills

| | Bank limit (AT-07) | Own limit (AT-08) |
|---|---|---|
| Steps | `op-maker` proposes "Bill payment", S$5,000 a day and S$10 a payment. `op-checker` approves. "Limits and switches" lists it for all channels | Satish sets Profile, Limits, Bills to S$10. The app says "Your new limit is set", "Your Bills limit applies now." |
| Then | Satish pays a S$20.00 bill to SP Services | The same |
| Expected | Refused, nothing booked | Refused, nothing booked |
| Actual | "Paid". Everyday 498900 to 496900, DEBIT 2000, `HUB-20261224-000002` | "Paid". Everyday 696400 to 694400, DEBIT 2000, `HUB-20261224-000005` |
| Screens | `bill-bank-limit-1-in-force`, `bill-bank-limit-2-paid` | `bill-own-limit-1-set`, `bill-own-limit-2-paid` |

Two more signs of the same fault:

- After S$31.00 of bills, the Limits screen reads "S$0.00 used today" for Bills (`bill-limits-screen`).
- The same S$31.00 counts as transfers between own accounts: the next own transfer had S$2,969 left of S$3,000.

**Likely cause, from reading the code.** The app and the back-office form use the type `SG_BILL`. The bill rows in `pay-limits.yaml` (`LIM-BILL-PWA`, `LIM-BILL-API`) match only `BILL_PAYMENT`, and the own limit is stored as `BILL_PAYMENT`. So a bill falls to `LIM-DEFAULT`, is counted as `INTERNAL_TRANSFER` with S$3,000 a day, and neither limit is found. A bank limit on "Transfer to another customer" (`SG_INTERNAL_THIRD_PARTY`) looks open to the same fault; that was not tested.

## How money was checked

Balances and entries were read from the simulated core before and after each payment, not from the screen. Amounts are in minor units.

| Payment | Paying account | Receiving account | Hub reference | On |
|---|---|---|---|---|
| AT-01 own transfer S$100.00 | Everyday 500000 to 490000, DEBIT 10000 | Savings 1000000 to 1010000, CREDIT 10000 | `HUB-20261224-000001`, same on both | A, B |
| AT-02 to DBS S$120.00 | Everyday 490000 to 478000, DEBIT 12000 | At another bank | `-000002` | A, B |
| AT-03 PayNow S$25.00 | Everyday 478000 to 475500, DEBIT 2500 | At another bank | `-000003` | A, B |
| AT-04 QR S$12.50 | Everyday 475500 to 474250, DEBIT 1250 | At another bank | `-000004` | A, B |
| AT-05 S$30.00, then S$31.00 | Everyday 474250 to 471250 to 468150 | At another bank | `-000005`, `-000006` | A, B |
| AT-06 rohan pays satish S$5.00 | Rohan Everyday 30000 to 29500, DEBIT 500 | Satish Everyday 468150 to 468650, CREDIT 500 | `-000007`, same on both | A, B |
| AT-09 S$3,000.00 | Everyday 468650 to 168650, DEBIT 300000 | At another bank | `-000008` | A, B |
| AT-13 own card S$11.00 | Everyday 700000 to 698900, DEBIT 1100 | `100-900001-0` 0 to 1100, CREDIT 1100 | `-000002`, same on both | B (also A) |
| AT-13 own loan S$12.00 | Everyday 698900 to 697700, DEBIT 1200 | `100-900002-8` 0 to 1200, CREDIT 1200 | `-000003`, same on both | B (also A) |
| AT-13 SP Services S$13.00 | Everyday 697700 to 696400, DEBIT 1300 | `acc_01JD000000000000000000SP01` 0 to 1300, CREDIT 1300 | `-000004`, same on both | B (also A) |
| AT-07 S$250.00 over the limit | 209250 before and after, no entry | No entry | None | B |
| AT-07 S$15.00 under the limit | Everyday 209250 to 207750, DEBIT 1500 | At another bank | `-000008` | B |
| AT-08 S$10.00, own limit used up | 493900 before and after, no entry | No entry | None | B |
| Own transfer S$1,500.00 over the type's daily limit | Everyday 700000 before and after, no entry | No entry | None | B |
| AT-11, blocked customer | 499000 before and after, no entry | No entry | None | A, B |
| AT-12 S$2,500.00, money locked | 499000 before and after, no entry | No entry | None | A, B |

Hub references start again at 1 on each fresh stack. For a payment to another bank the simulated core books only the debit; it has no settlement account to credit (ADR-0008, question 2, is open). So "debits equal credits" is proven only for payments inside the bank.

## Balances right after a payment

After each payment the test pressed "Done" and compared the balance on Home with the core. **Every one was already right when Home appeared, with no page load.** Measured on B for: own transfer, bank account, PayNow, QR, saved payee, a payment from another customer, a signed payment of S$3,000.00, own card, own loan, SP Services, S$15.00 under the bank limit, and S$30.00 under an own limit.

## Refusal screens

Checked on B at 1440x900 and 390x844. Nothing overlaps, nothing scrolls sideways, and the main button is in view.

| Case | What the customer reads | Buttons |
|---|---|---|
| Own daily limit of S$400 used up, then S$10 | "S$10 is more than today allows", "You have used all of today's limit." Sent today S$400, Left S$0, Daily limit S$400 | "Back to home", "Change my limit" (it opens Limits) |
| Daily limit of one payment type: S$2,000 moved between own accounts, then S$1,500 | "S$1,500 is more than today allows", "You can still send S$1,000 to Everyday today." Sent today S$2,000, Left S$1,000, Daily limit S$3,000 | "Send S$1,000 now", "Change amount", "Back to home" |
| Bank limit for one payment, S$250 | "S$250 is above your limit for one payment", "You can send up to S$200 in one payment." | "Send S$200 now", "Change amount", "Back to home" |

The first case counts the S$370.00 of payments in the demo data: S$370.00 plus a payment of S$30.00 uses up S$400.00.

## AT-01 to AT-26

| Id | Case | Result | On | Evidence |
|---|---|---|---|---|
| AT-01 | Own transfer | Pass | B | Both entries above. Screens `at01-*` |
| AT-02 | Pay another bank | Pass | B | S$120.00 to DBS. "Sent" shows "Bank reference" with the core's own reference, without help from the test. PayNow and QR receipts show theirs too. At 390 px it stays on one line. Screens `at02-*` |
| AT-03 | PayNow proxy, name check | Pass | B, G | Masked name before confirm, "Sent". `80000000`: "That number is not on PayNow", no way on. `demo-pay-proxy-qr.sh`: `OK: 1 proxy ... S$25.00 ... COMPLETED`. Screens `at03-*` |
| AT-04 | SGQR | Pass | B, G | Amount fixed by the code, "Sent". Script: `OK: 2 QR ... COMPLETED, status shows SGQR`, `OK: 3 QR amount mismatch ... REJECTED QR_AMOUNT_MISMATCH, nothing sent`. Screens `at04-*` |
| AT-05 | First payment to a new payee needs step-up | Pass | B | S$30.00 asks for the code, S$31.00 does not. Screens `at05-*` |
| AT-06 | PayNow registration | Pass | B | Satish links `91234567`; rohan sees the masked name and pays S$5.00, booked on both sides. After "Remove link": "That number is not on PayNow". Screens `at06-*` |
| AT-07 | Bank cap by four eyes | Pass as scripted. **Fails for bills** | B, G, H | By hand: `op-maker` proposes S$5,000 a day and S$200 a payment and has no approve button; `op-checker` sees before and after and approves. S$250.00 is refused, then S$15.00 is sent. Per channel: `demo-m2.sh`, `55 PASS, 0 FAIL`. Screens `at07-*` |
| AT-08 | Own lower limit | Pass as scripted. **Fails for bills** | B, G, H | App: own bank transfer limit of S$400, used up, S$10.00 refused. `demo-m2.sh` section 3 for the raise that waits |
| AT-09 | Step-up and signing | Pass | B, G | S$3,000.00 approved on the sheet, "Sent". `demo-step-up.sh`: `OK: 1 confirmed ... S$1,000.00 ... COMPLETED`, `OK: 2 expired ... REJECTED STEP_UP_EXPIRED, nothing sent`. Screens `at09-*` |
| AT-10 | Anti-scam | Pass | G, H | `demo-m2.sh` sections 1, 4 and 7. Not repeated by hand |
| AT-11 | Kill switch and screening | Pass | B, G, H | `demo-m2.sh` sections 5 and 6 (G, H). In the app (B), with Satish blocked by two operators (`200 APPROVED`): "This payment is paused", "Payments are paused on your account.", one button, nothing booked. Screen `at11-1-paused` |
| AT-12 | Money Lock | Pass | B, G, H | `demo-money-lock.sh`: `10 checks: 10 PASS, 0 FAIL`. App: "Some of your money is locked", Everyday S$4,990.00, Locked S$3,000.00, Available S$1,990.00. Screens `at12-*` |
| AT-13 | Bill payment | Pass | B, G, H | Own card, own loan and SP Services paid in the app, each with step-up, "Paid" and the same bank reference on both accounts. `demo-m3.sh`: `31 checks: 31 PASS, 0 FAIL`, wrong reference refused. Screens `at13-*` |
| AT-14 | Scheduled and recurring | Pass | G, H | `demo-m3.sh` checks 8 to 18. Not repeated by hand |
| AT-15 | GIRO / eDDA | Pass | B, G, H | App: the request of Harbour Life Insurance is approved with step-up, "can collect up to S$300.00 each time". `demo-m3.sh` checks 24 to 31. For the refused first try see below. Screens `at15-*` |
| AT-16 | Status always known | Pass | G, H | `demo-m4.sh` checks 2 to 5. `demo-m0.sh`: `OK: 3 lost ... COMPLETED by a status query after 27 s`. `demo-acl.sh` (G). Not repeated by hand |
| AT-17 | Recall and return | Pass | G, H | `demo-m4.sh` checks 6 to 12. Not repeated by hand |
| AT-18 | Money received | Pass | B, G | Scene `inbound-credit`: one alert, and the same hub message again adds none. App: "Money received", "SGD 55.00 arrived from T** W*** M***." Screens `at18-*` |
| AT-19 | Repair with four eyes | Pass | B, G, H | The checker cannot claim. The maker cannot send without a reason and has no approve button. The checker reads the change and the reason in words, and approves. `demo-m5.sh`: `25 checks: 25 PASS, 0 FAIL`. Screens `at19-*` |
| AT-20 | Search, trace and match | Pass | B, G, H | Search, trace, evidence file with a fingerprint. `demo-m5.sh` checks 12 to 25. Match screen: 5 lines to check, "Missing at the hub", "Missing on our side", "Differs", and "Nothing changes by itself." Screens `at20-*` |
| AT-21 | Overseas | Pass | B, G, H | Scene `fx-expiry` (B): `FX_QUOTE_EXPIRED`, "The rate has run out. Nothing was sent." `demo-m6.sh` (G, H): all `OK` lines, including `CORRIDOR_CAP_EXCEEDED`, `409 CASE_CHANGED` and `SENT > AT_INTERMEDIARY > CREDITED` |
| AT-22 | New type by configuration | Pass | B | S$500.00, S$400.00, S$490.00 and S$480.00 `COMPLETED`; S$600.00 `PER_PAYMENT_LIMIT_EXCEEDED`; S$470.00 `LIMIT_EXCEEDED`, "You have SGD 130.00 left today". Profile check passes |
| AT-23 | Changed type by configuration | Pass | B, G | Scene `config-change`, checks 18 to 26: refused `LIMIT_EXCEEDED` with `pay-limits version 2`, then the first content is back in force and a payment goes through |
| AT-24 | Fault: no hub answer | Pass | B, G | Scene `no-answer`: the customer reads `PENDING`, never "sent"; the payment is in the repair queue as `OUTCOME_UNKNOWN` |
| AT-25 | Fault: hub reject | Pass | B, G | Scene `hub-reject`: `REJECTED INSUFFICIENT_FUNDS`, "No money moved." |
| AT-26 | Fault: return after settle | Pass | B, G | Scene `return-after-settle`: one `RETURN` entry of 100360, one alert, "It came back". App: "SGD 1,003.60 is back in your account." Screen `at18-1-alerts` |

### Why the first try of AT-15 was refused

It is the edge limit, not the direct debit. The edge allows 10 commands a minute from one address. Straight after `demo-pay-proxy-qr.sh` that budget is spent, and the approval answers:

```
POST /v1/payments/direct-debits/MND-TQJLOJ-000001:approve 429 retry-after 46
{"title":"Too many requests","code":"RATE_LIMITED","detail":"Retry after 46 seconds"}
```

The same approval passes after 75 seconds. The app reads only "That did not go through. Nothing changed.": it does not say to wait. Screen `at15-4-no-wait`.

## The hub clock after `demo-m6.sh`

`demo-m6.sh` moves the hub's simulated clock two days ahead to show an overseas payment arriving. The clock never goes back. A payment made afterwards carries a "valid until" time taken from the real clock, which the hub reads as two days past, so the payment is refused with `VALID_UNTIL_PASSED` and nothing is sent. This is how the simulator works, not a fault of the product. Run `demo-m6.sh` last, and reset the stack before any other payment.

This is read from the script and the hub contract. No payment was made after `demo-m6.sh` in this run.

## What was run more than once

| Case | First try | Why, and what changed |
|---|---|---|
| R1, R1b and R2 | Passed on A | Repeated on B after #638, because limits, refusals and the demo data changed. Passed |
| AT-15 with no wait | Passed on A, so the cause stayed open | Repeated on B straight after a script. It was refused, as described above |
| Limit on bills | The limit was not set (A) | The test picked a value the form does not have. Corrected to "Bill payment"; the limit was then set, and it did not hold |
| Own loan and SP Services on B | Refused by the edge limit | The test left no wait between sign-ins. With 80 seconds between them, all three pass |
| Refusal for one payment type | The test stopped | It first moved S$8,000 between own accounts, over their S$3,000 daily limit. The product was right to refuse. The test now uses that limit |
| Own limit on bills | The test stopped at "Pay again?" | It repeated the same bill a second time that day. Run on a stack without that bill |

No expected amount or text was relaxed.

## M1 to M6

| Milestone | Scripts | Verdict |
|---|---|---|
| M1 #298 | There is no `tools/demo-m1.sh`. `demo-m0.sh`, `demo-pay-proxy-qr.sh` and `demo-step-up.sh` pass | Cases pass |
| M2 #309 | `demo-m2.sh`: `55 PASS, 0 FAIL`. `demo-money-lock.sh`: `10 PASS, 0 FAIL` | Scripts pass. **Limits on bills fail** |
| M3 #317 | `demo-m3.sh`: `31 PASS, 0 FAIL` | Cases pass |
| M4 #325 | `demo-m4.sh`: `17 PASS, 0 FAIL` | Cases pass |
| M5 #332 | `demo-m5.sh`: `25 PASS, 0 FAIL` | Cases pass |
| M6 #339 | `demo-m6.sh`: all `OK` lines, no failure | Cases pass |

The counts are from the hosted `demo` job on `9be41e59`, which passes. On B, `scene all` gives `26 PASS, 0 FAIL`, `demo-m5.sh` `25 PASS, 0 FAIL` and `demo-money-lock.sh` `10 PASS, 0 FAIL`. The gate of #638 adds `demo-payments.sh full`: `SUITE RESULT: PASS`.

## Earlier issues checked again

| Issue | Result |
|---|---|
| #619 bank reference on the receipt | Fixed (AT-02) |
| #622 own card and own loan bills | Fixed (AT-13) |
| #628 wrong limit on the refusal | Fixed (AT-07) |
| #636 seeded payments skew the amount left | Fixed. S$370.00 used today is shown and counted |
| #635, #639 refusal can miss its figures or its time | The figures showed in every refusal of this run. The timing cases are proven by the gate of #638, not here |
| #555 `demo-m2.sh` leaves limits lowered | Open. Reset the stack after it |
| #606 no channel choice in the limit form | Open |

## Findings

| What | Weight | Issue |
|---|---|---|
| Limits on bills do not hold | High: a control the bank and the customer rely on | New |
| Direct debit approval does not say "too many requests" or how long to wait | Low | New |
| Back-office tables at 1440x900 cut off their last column: Status in search, the amount in "Match with the hub". Search also says "1 payments found" (`at20-1-search`, `at20-4-match`) | Low | New |
| `SCRIPT.md` is out of date: AT-13 still has the "Known failure" note for #622; Evidence names the old commit; AT-06 shows 8 stars where the screen shows 7 | Low | None yet |

## Known gaps

1. **Isolation between banks** was not tried on the stack: only `bank-a` is seeded. `demo-m2.sh` shows that another customer cannot read a payment.
2. **Day rollover** was not run: no reset of the daily limit at midnight.
3. **Performance** was not measured.
4. **Scripts not repeated by hand on B:** `demo-m0`, `demo-acl`, `demo-m2`, `demo-m3`, `demo-m4`, `demo-m6`. They are cited from G and H.
5. **The back-office limits screen after `demo-m2.sh`** (three rows: all channels, web, mobile) was last seen in the morning run on `9c79c1f5`. It was not captured again.
6. **The receipt of a returned payment** (AT-17) was checked by script. Its screen was not captured.
7. **The limit on `SG_INTERNAL_THIRD_PARTY`** was not tested.

## How to replay

```
tools/demo-payments.sh reset   # R1: customer RUN=R1 SPACE=80000, back office RUN=R1
tools/demo-payments.sh reset   # R1b: demo-pay-proxy-qr.sh; customer RUN=R4-giro-nowait (after scene edda-request) shows the 429;
                               #      75 s, customer RUN=R4-giro; demo-step-up.sh; 90 s, the AT-22 steps of SCRIPT.md;
                               #      90 s, CAP_DAILY=5000 back office RUN=R2b, customer RUN=R2c
tools/demo-payments.sh reset   # R2: demo-money-lock.sh, customer RUN=R2; block Satish (SCRIPT.md R2), customer RUN=R2b
tools/demo-payments.sh reset   # Bills and refusals: customer RUN=X-type; 75 s, RUN=X-bills SPACE=80000; 80 s, RUN=X-ownbill
tools/demo-payments.sh reset   # Bank limit on bills: CAP_TYPE=SG_BILL CAP_DAILY=5000 CAP_PER=10 back office RUN=R2b,
                               #      customer RUN=X-billcap; 75 s, RUN=X-refusals SPACE=80000
tools/demo-payments.sh reset   # R4: scene all, customer RUN=R4, demo-m5.sh, back office RUN=R4
docker compose -f deploy/compose.yml down -v
```

Copy the specs from `mvp-run/` into `channels/customer-web/e2e/` once the stack is up, and remove them before the next reset. From `channels/customer-web` run `E2E_BASE_URL=http://localhost:8080 RUN=R1 SPACE=80000 npx playwright test e2e/customer.spec.ts --project=phone`. Use `http://localhost:8083` for `backoffice.spec.ts`. `RUN=X-billcap` and `RUN=X-ownbill` fail until the defect is fixed. Leave 60 to 90 seconds between runs.
