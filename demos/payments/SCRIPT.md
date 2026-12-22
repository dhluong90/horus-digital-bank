# Payments demo script: AT-01 to AT-26

The step-by-step run of the 26 acceptance cases of the payments goal (the list is in #344; the goal is in `docs/roadmap-payments.md`). A person who never met the authors can replay it from a fresh clone. The same text drives the review video (see [Recording plan](#recording-plan)).

## Before you start

| Item | Value |
|---|---|
| Tools | JDK 25, Maven 3.9, Node 22, Docker with Compose v2, `curl`, `jq`, `openssl`, `python3` |
| Clone | `git clone https://github.com/dhluong90/horus-digital-bank && cd horus-digital-bank` |
| Customer app | http://localhost:8080 (one origin: app and API through the edge) |
| Customer | `satish`, password `Satish-demo-1`. Accounts: Everyday `100-200001-1` S$5,000.00, Savings S$10,000.00. Second customer: `rohan`, `Rohan-demo-1` |
| Step-up code | `246810` (demo verifier, field "Code") |
| Back office | http://localhost:8083. Operators `op-maker` / `Maker-demo-1` (maker) and `op-checker` / `Checker-demo-1` (checker). The scripts call the same operator API on `127.0.0.1:8082` (published for the demo only) |
| Simulated bank | Payment hub control API on `127.0.0.1:8092` (client `acl-demo`). Seeded payees: PayNow mobile `+6591112222` (registered name shown masked as `T** W** M***`); SGQR of Kopi Corner Pte Ltd, S$12.50 fixed |
| Edge rate limit | 10 commands (POST) a minute per caller. A `429 RATE_LIMITED` means wait the seconds it names and repeat |

Every run starts from a known state. The one command is:

```
tools/demo-payments.sh reset
```

Expected last lines: `PASS` lines for "Satish is signed in and holds his Everyday account", "op-maker and op-checker signed in", "the back office answers and names its client" and "the hub's simulator control API answers", then `RESULT: PASS`. It takes about 5 minutes the first time. Check the edge: `curl -s localhost:8080/actuator/health` returns `{"groups":["liveness","readiness"],"status":"UP"}`.

## Runs and order

Three runs, in this order. Some cases change state that later cases cannot share. The video is cut back into AT order. Never reorder inside a run.

| Run | Start with | Cases | Why this place |
|---|---|---|---|
| R1 | `tools/demo-payments.sh reset` | AT-01 to AT-06, AT-09, AT-12, AT-22, AT-19, AT-20 (screens) | Customer app, then the customer scripts, then the back-office screens on the same stack. The repair seed case is still unresolved here |
| R2 | `tools/demo-m2.sh` | AT-07, AT-08, AT-10, AT-11 | It builds its own fresh stack (`down -v`), takes 10 to 20 minutes, and leaves a lowered customer limit that holds for 24 hours |
| R3 | `tools/demo-payments.sh full` | AT-13 to AT-18, AT-20 (match), AT-21, AT-23 to AT-26 | Resets, plays seven scenes (AT-23 is one of them), then `demo-m3`, `demo-m4`, `demo-m5`, `demo-m6`. `demo-m6` moves the hub clock for good, so it runs last |

Order of the whole recording: R1, R2, R3. The edge allows 10 commands a minute per caller. Leave about 90 seconds between two scripts that sign in as Satish (for example `demo-pay-proxy-qr.sh` and `demo-step-up.sh`). A `429 RATE_LIMITED` names the seconds to wait.

A step marked "after #563", "after #565" or "after #566" depends on a pull request that is approved and not yet merged. Remove the mark when it merges.

Evidence on `main` (clean stack): scenes 20 of 20 PASS; `demo-m3` 31 of 31; `demo-m4` 17 of 17; `demo-m5` 25 of 25; `demo-m6` PASS; `tools/demo-m2.sh` 55 PASS, 0 FAIL. See https://github.com/dhluong90/horus-digital-bank/pull/544#issuecomment-7965276703. The `config-change` scene (#561) and the back office at port 8083 (#562) were added later; `demo-pay-proxy-qr.sh` and `demo-step-up.sh` pass on `main` (#545, #546).

## Scene types

- **Customer UI.** Browser at 1440x900 on http://localhost:8080.
- **Back-office UI.** Browser at 1440x900 on http://localhost:8083. Sign in at Keycloak as `op-maker` or `op-checker` (use a private window for the second user). Screens: Repair `/repair`, Approvals `/approvals`, Limits `/limits`, Search `/search`, Match `/match`.
- **Terminal.** A shell in the repository root.

---

## R1. Customer app (run after `tools/demo-payments.sh reset`)

Open http://localhost:8080. Sign in as `satish` / `Satish-demo-1` (fields "Username" and "Password", button "Log in").

### AT-01 Own transfer
Capability: the customer moves money between his own accounts and both balances change.
Scene: customer UI.
Steps:
1. Home shows Everyday S$5,000.00 and Savings S$10,000.00.
2. Tap Transfer. From Everyday, to Savings, amount `100.00`, Review, Confirm.
3. Wait about a second. Go back to Home.

Expected: the receipt appears without a refresh and carries the payment reference. Everyday S$4,900.00, Savings S$10,100.00. The hub settled the order and the balances are read from the core.

### AT-02 Pay another bank's account
Capability: the customer pays an account at another bank and the receipt shows the hub's reference.
Scene: customer UI.
Steps:
1. Pay, then "To an account number". Choose a bank: "DBS Bank Ltd". Account number `0123456789`. Name on the account `Lim Mei Ling`. Continue.
2. Amount `120`. Review. Send S$120.00.
3. This is a new payee, so "Confirm it's you" opens. Enter Code `246810`, Confirm.

Expected: the screen reads "Sent". The receipt shows the hub reference. Everyday falls by S$120.00.

### AT-03 PayNow proxy with name check
Capability: the customer sees the registered name, masked, before he confirms; an unknown mobile is refused in words.
Scene: customer UI.
Steps:
1. Pay, then PayNow. Mobile `91112222`. Check the name.
2. Read the name. Continue, amount `25`, Review, Send S$25.00. Confirm the step-up with `246810` if asked.
3. Back to PayNow. Mobile `80000000` (not in the directory). Check the name.

Expected: step 1 shows `T** W** M***` and the masked number. The payment settles ("Sent"). Step 3 shows a plain-words message that the number is not registered, with no name and no way to continue.

Terminal proof (after the UI steps of AT-05, below): `tools/demo-pay-proxy-qr.sh`. It checks the PayNow name and pays S$25.00 to `+6591112222`. Then it checks the SGQR, pays S$12.50, reads back type `SGQR`, and shows a different amount `REJECTED QR_AMOUNT_MISMATCH`.

### AT-04 SGQR
Capability: a merchant QR fixes the payee and the amount.
Scene: customer UI.
Steps:
1. Pay, then "Scan or paste a QR". Paste into "QR code text":
   `00020101021226370009SG.PAYNOW010120210201912345K03010520400005303702540512.505802SG5919KOPI CORNER PTE LTD6009Singapore63044A40`
2. Read the code.
3. Continue. Send S$12.50.

Expected: the merchant name Kopi Corner Pte Ltd is shown, with "The code sets this amount." The amount cannot be edited. The payment settles ("Sent"). No "Save as payee" button appears. The terminal run (AT-03) also shows a different amount refused with `QR_AMOUNT_MISMATCH`.

### AT-05 Payees and first-payment step-up
Capability: the first payment to a new payee asks "Confirm it's you"; the second does not.
Scene: customer UI.
Steps:
1. Payees, "Add a payee". Name `Rohan at DBS`, bank "DBS Bank Ltd", account `5550001112`. Save payee. Enter `246810`.
2. Pay that payee S$30.00. Review shows "New payee. We will ask you to confirm it is you." Send. Enter `246810`.
3. Pay the same payee S$31.00. Send.

Expected: the first payment asks for the code and ends "Sent". The second ends "Sent" with no code step. (Use a different amount in step 3 so the repeat-payment warning does not interrupt.)

Terminal proof: wait about 90 seconds after `demo-pay-proxy-qr.sh`, then run `tools/demo-step-up.sh`. A S$1,000.00 payment to Lim Mei Ling waits in `PENDING_AUTH`, is confirmed with the demo code and is sent. The same payment left unconfirmed ends `REJECTED STEP_UP_EXPIRED` and releases the daily limit (set `STEP_UP_TIMEOUT=PT20S` and `STEP_UP_WAIT=60` to see it quickly; see the header of the script).

### AT-06 PayNow registration
Capability: the customer links his mobile so others can pay him, and removes it again.
Scene: customer UI, two sessions.
Steps:
1. As satish: Profile, "Receive with PayNow". "Nothing linked yet." Enter `81110001` in "Your mobile number or NRIC", "Link it", code `246810`.
2. See "PayNow is linked". Done. The page shows `Mobile ****0001`.
3. In a second private window sign in as `rohan` / `Rohan-demo-1`. Pay, PayNow, mobile `81110001`, Check the name.
4. As satish: Remove link, confirm with `246810`.
5. As rohan: check the same number again.

Expected: step 3 shows Satish's masked name. After step 4 the page reads "Nothing linked yet." Step 5 finds no registered name.

### AT-09 Step-up and signing
Capability: a large payment is signed by the customer; a token signed for one amount is refused for another.
Scene: customer UI, then terminal.
Steps (UI):
1. Pay, "To an account number", DBS Bank Ltd, `0123456789`, `Lim Mei Ling`, amount `3000`, Review, Send S$3,000.00.
2. The sheet "Approve this payment" shows Amount S$3,000.00 and To Lim Mei Ling, and the text "Your approval covers these details." Code `246810`, Confirm.

Expected (UI): the order ends "Sent". The sheet shows no reason for the check (no word about scam or risk).

Steps (sign step, terminal): `tools/demo-step-up.sh` (see AT-05). It shows the sign step on a S$1,000.00 order.

Steps (changed amount, after #563): run the test #563 adds for a domestic payment (named in that pull request). It signs for one amount and submits another.

Expected (changed amount, after #563): the token signed for one amount is refused for another and nothing is sent. The overseas version, `409 CASE_CHANGED`, is in `tools/demo-m6.sh` step 4 (R3, AT-21).

### AT-12 Money Lock
Capability: locked funds cannot be sent; unlocking needs step-up and a wait.
Scene: customer UI, then terminal.
Steps (UI):
1. Profile, "Money Lock". Read "Unlocking needs an extra check and takes 48 hours."
2. "Lock money", amount `3000`, "Lock S$3,000.00". Screen "This money is locked", Everyday ••• 0001. Done.
3. Pay S$4,000.00 to a saved payee or an account at another bank.
4. Profile, Money Lock, ask to unlock. Enter `246810`.

Steps (terminal, after #565): wait about 90 seconds after the last script, then run `tools/demo-money-lock.sh` (10 checks). Both routes use Satish's Everyday account. After #565 merges, run them in turn once and fix the order here.

Expected: locking S$3,000 leaves S$2,000 free in the availability read. A S$10 payment completes. A payment above the free amount is `REJECTED FUNDS_LOCKED` with the locked-money wording and nothing is sent. Unlock needs step-up and shows a 48-hour wait; the money stays locked. The wait itself is not shown running. The UI steps work today; the script is after #565.

---

## R1, part 2. Terminal checks and back-office screens

Run in this order, with about 90 seconds between scripts: `tools/demo-pay-proxy-qr.sh` (AT-03, AT-04), `tools/demo-step-up.sh` (AT-05, AT-09), `tools/demo-money-lock.sh` (AT-12, after #565). They are described under their cases. Then the back-office screens (AT-19, AT-20) and the AT-22 steps.

### AT-22 New type by configuration
Capability: a payment type that exists only as configuration is offered and paid like any other, with its own limits and wording.
Scene: terminal, then customer UI.
Steps:
1. Terminal:
   ```
   curl -s -c /tmp/jar -H 'Content-Type: application/json' \
     -d '{"username":"satish","password":"Satish-demo-1"}' localhost:8080/v1/sessions -o /dev/null -w '%{http_code}\n'
   curl -s -b /tmp/jar localhost:8080/v1/payments/methods | jq -c '.data[] | {type, available}'
   ```
2. Terminal, the change itself (the six lines of `docs/how-to/add-a-payment-type.md`) and its checks:
   ```
   tools/apply-profile.sh --check profiles/bank-a/profile.yaml
   tools/apply-profile.sh --emit-audit profiles/bank-a/profile.yaml
   ```
3. Show `SG_FAMILY_ALLOWANCE` in `profiles/bank-a/profile.yaml` and the row `LIM-FAMILY-ALLOWANCE` in `process/payment-process/src/main/resources/rules/pay-limits.yaml`.
4. After #563: pay a PayNow mobile with the family allowance method (AT-03 route) and read the payment back.
5. After #563: a payment past the daily limit is refused.
6. After #566: pay S$600.00, then S$400.00.

Expected: step 1 prints `201`, then five lines ending with `{"type":"FAMILY_ALLOWANCE","available":true}`. Step 2 `--check` passes; `--emit-audit` prints one `profile.applied.v1` event with the profile version, the SHA-256 of the file and the payment types. Step 4 (after #563): the read-back shows `channelType: FAMILY_ALLOWANCE`. Step 5 (after #563): the refusal names the limit and what is left. Step 6 (after #566): S$600.00 is `REJECTED PER_PAYMENT_LIMIT_EXCEEDED` and S$400.00 completes. The type has its own limits and wording (S$500 a payment, S$2,000 a day in the profile) and runs through the same process.

### AT-19 Repair with four eyes (back-office screens, same stack)
Capability: an UNKNOWN payment is resolved with hub evidence by one operator and approved by a second.
Scene: back-office UI at http://localhost:8083. The terminal version is `tools/demo-m5.sh` checks 1 to 8 in R3.
Steps:
1. Sign in as `op-checker` and open Repair. The seed case `rpr_01JD0000000000000000SEED01` (payment `pmt_01JD0000000000000000SEED01`, S$250.00) is listed with reason, age and amount. Try to claim it: the checker has no claim button.
2. Sign in as `op-maker` (private window). Claim the case, store a hub status check as evidence, prepare RELEASE.
3. Open Approvals. As `op-maker` there is no approve button for the case.
4. As `op-checker` open Approvals, read the diff, approve.

Expected: the case is `DONE`, the order `FAILED NOT_RECEIVED_BY_HUB`, nothing is sent to the hub. The audit holds both users. The seed case resolves once. Do not run `demo-m5.sh` on this stack; R3 resets first.

### AT-20 Search and trace (back-office screens, same stack)
Capability: an operator finds a payment and reads each step with rule versions, and exports evidence with a reason and masked names.
Scene: back-office UI. The match view is in R3.
Steps: as `op-maker` open Search, filter on the S$120.00 payment of AT-02 or a Reference of the seed order, open its trace, export evidence with a reason.
Expected: the trace lists process, hub and audit steps in time order with rule set and version on each decision. The evidence file shows masked names and the reason.

---

## R2. Controls (run `tools/demo-m2.sh`)

One command runs every control and prints one PASS or FAIL line per check. The summary reads 55 PASS, 0 FAIL. The section numbers below are the script's own (see the header of `tools/demo-m2.sh`).

### AT-07 Bank cap by four eyes
Capability: a cap lowered by one operator and approved by a second refuses the next payment above it; self-approval is refused.
Scene: terminal, then back-office UI at http://localhost:8083 (the stack `demo-m2.sh` leaves running).
Steps: in the `tools/demo-m2.sh` output read section 2, "bank caps with four-eyes". Then in the back office: as `op-maker` open Limits, propose a lower cap for one channel; as `op-checker` open Approvals and read the cap before and after; try approving as `op-maker` first.
Expected: the proposer cannot approve their own cap (`422 FOUR_EYES_REQUIRED`). No cap holds before approval. After approval a S$250.00 payment on the web is refused by the S$200.00 web cap (`REJECTED LIMIT_EXCEEDED`); the stricter of the channel cap and the ALL cap wins.

### AT-08 Own lower limit
Capability: the customer lowers his own limit and is refused above it; a raise waits.
Scene: terminal; the customer screen is Profile, Limits.
Steps: read section 3, "customer lower limits".
Expected: a lowered FAST limit of S$30.00 applies at once and S$41.00 to another bank is refused. A limit above the bank maximum is `422 LIMIT_ABOVE_BANK_MAXIMUM`. A raise to S$80.00 needs step-up and waits (`pendingEffectiveAt` 24 hours away); the old limit holds meanwhile.

### AT-10 Anti-scam
Capability: a new device is cooled off, a repeat payment is warned and a risky payment is held for a call-back.
Scene: terminal.
Steps: read section 7 (new-device cooling-off), section 1 (repeat-payment warning) and section 4 (call-back hold).
Expected: with cooling-off on, a payment to a new payee is `REJECTED COOLING_OFF_ACTIVE` and `opensAt` is 12 hours away. The same S$43.21 to a saved payee is warned and not sent; "send again" completes it, "don't send" ends it `REJECTED DUPLICATE_DECLINED`. A payment to a mule-listed account is held (`callBackBy`, `holdExpiresAt`); the customer read names no reason or score; an operator releases it, or the system cancels it at expiry.

### AT-11 Kill switch and screening
Capability: an operator switches a payment type off with a second person; a screening hit holds the order.
Scene: terminal.
Steps: read section 6 (kill switch and operator block) and section 5 (screening).
Expected: the maker proposes `SG_FAST_ACCOUNT` off; nothing changes until `op-checker` approves; then `REJECTED PAYMENT_TYPE_SUSPENDED`. Switching it back on needs both. A true screening hit ends `REJECTED PAYMENT_BLOCKED` with no reason shown; a possible hit stays `PENDING`, held for review.

R3 resets the stack itself.

---

## R3. Status, repair, overseas, faults (run `tools/demo-payments.sh full`)

One command: reset, seven scenes, then the suite. To record cases one at a time, run `tools/demo-payments.sh reset`, then `tools/demo-payments.sh scene <name>` for a scene. For the recording run the four scripts one at a time (`tools/demo-m3.sh`, `demo-m4`, `demo-m5`, then the back-office match screen, then `demo-m6` last) in place of `suite`. `tools/demo-payments.sh scene list` prints the scene names. Expected end of a full run:

```
== Scenes: PASS (every check PASS, 0 FAIL)
SUITE RESULT: PASS
RESULT: PASS
```

### AT-13 Bill payment
Capability: the customer pays a utility bill and the bank's own card; a wrong reference is refused before it is sent.
Scene: terminal (the customer screen is Pay, "Pay a bill").
Steps: read `tools/demo-m3.sh` checks 1 to 3.
Expected: a SINGTEL bill with reference `SG20261234` is `COMPLETED`. The `OWN-CARD` biller is paid. A wrong reference is refused in plain words and nothing is sent.

### AT-14 Scheduled and recurring
Capability: a scheduled payment re-checks everything on its day; a monthly plan makes orders and one can be skipped.
Scene: terminal.
Steps: read `tools/demo-m3.sh` checks 4 to 7.
Expected: a payment dated on a Saturday waits (`PENDING` with `scheduledFor`) and moves to a business day. On its day it is refused because the cap was lowered in between. The customer cancels a scheduled payment. A repeating plan makes a standing instruction and a first order; skip, lower the amount and stop all work. The cap is raised again, so the stack is left as found.

### AT-15 GIRO / eDDA
Capability: the customer approves a direct debit with a limit, is alerted to a debit, and a debit after cancel is refused.
Scene: terminal (the customer screen is Pay, direct debits).
Steps: read `tools/demo-m3.sh` checks 9 to 11. The scene `tools/demo-payments.sh scene edda-request` shows the request arriving.
Expected: the biller's request reaches Satish as `PENDING_APPROVAL`; he approves with step-up. A debit under the mandate arrives as an advice, shows under the direct debit and raises an alert. After cancel the next debit is refused.

### AT-16 Status always known
Capability: while the hub has not answered, the customer is told "Pending", then sees the real outcome; the order is never sent twice.
Scene: terminal.
Steps: read `tools/demo-m4.sh` checks 1 and 2 (hub holds the payment pending, then settles). For the lost answer, `tools/demo-m0.sh` scenario 3 ("lost") and the `hub` part of `tools/demo-acl.sh` show the order queried once.
Expected: the receipt says the receiving bank has not confirmed it and not to pay again. When the window closes the receipt reads "Sent". The hub is queried once and the order is never resubmitted.

### AT-17 Recall and return
Capability: the customer asks for a settled payment back; an operator approves; the hub returns it and the customer is alerted.
Scene: terminal (the customer screen is the payment's receipt, "Ask for it back").
Steps: read `tools/demo-m4.sh` checks 3 to 7.
Expected: the recall (reason `MISTAKE`) is `201`, case `REQUESTED`. An operator approves and the hub accepts. The order becomes `RETURNED` once, one `RETURN` entry sits next to the debit, the customer gets `PAYMENT_RETURNED`, and the receipt says so in words.

### AT-18 Money received
Capability: money arriving from another bank alerts the customer and shows in his activity.
Scene: terminal, then customer UI.
Steps:
1. `tools/demo-payments.sh scene inbound-credit`
2. Customer UI: the alerts list and the account activity.

Expected: the hub accepts the credit advice (`202`); one `CREDIT_RECEIVED` alert; the sender's name is masked (`T** W*** M***`). The same hub message again adds no second alert. The activity entry is read from the core.

### AT-20 Match (planted mismatch)
Capability: a match run lists matched, mismatched and missing orders, is idempotent for the day, opens a repair case for a mismatch and changes no order. Search and trace are in R1.
Scene: terminal, then back-office UI.
Steps: `tools/demo-m5.sh` (checks 1 to 8 repair the seed case, AT-19 in the terminal; checks 9 to 15 are search, trace, evidence and match). Then, as `op-maker` at http://localhost:8083, open Match and read the day's run and the planted mismatch.
Expected: search with a filter and a cursor works. The trace carries rule set and version on each decision. An evidence file exports with a reason and masked names. The match run lists matched, mismatched and missing orders, a second run for the day is the same run, the mismatch has a repair case and no order changed. The `demo-m5.sh` seed case resolves once; the full run resets first.

### AT-21 Overseas
Capability: a SWIFT payment shows the firm rate and fees first; an expired quote is refused; PayNow India stops at the cap.
Scene: terminal (screens: Pay, overseas).
Steps: `tools/demo-m6.sh` (it runs last in the suite). The expiry case is also the scene `tools/demo-payments.sh scene fx-expiry` (about 2 minutes of waiting).
Expected: a firm quote for USD 1,000.00 shows the fee for OUR, SHA and BEN. A PayNow India quote shows the corridor cap (demo value S$1,000.00); a larger one is refused `CORRIDOR_CAP_EXCEEDED`. The beneficiary is shown masked; signing a stale view is `409 CASE_CHANGED`. A lapsed rate ends `REJECTED FX_QUOTE_EXPIRED` with the words "The rate has run out". Tracking moves from Sent to Credited as the hub clock moves. Corridor caps and fees are demo values.

### AT-24 Fault: no hub answer
Capability: the hub never answers; the order does not read "sent" and goes to repair.
Scene: terminal.
Steps: `tools/demo-payments.sh scene no-answer`
Expected: PASS "the customer is not told it was sent" (status `PENDING`, `PROCESSING`, `UNKNOWN` or `IN_PROGRESS`) and PASS "the payment lands in the repair queue" with a `caseId`.

### AT-25 Fault: hub reject
Capability: the hub rejects the order and the customer is told in plain words.
Scene: terminal.
Steps: `tools/demo-payments.sh scene hub-reject`
Expected: PASS "the customer sees the payment rejected": `REJECTED` with `reasonCode` and `reasonMessage` for the hub's reason `AM04`.

### AT-26 Fault: return after settle
Capability: a settled payment is returned on a fresh order; the customer is alerted and the receipt says so.
Scene: terminal.
Steps: `tools/demo-payments.sh scene return-after-settle`
Expected: three PASS lines: one `RETURN` entry is booked; one `PAYMENT_RETURNED` alert; the receipt reads "It came back".

### AT-23 Changed type by configuration
Capability: a payment type's limit and wording change at run time by a maker and a checker, the next payment follows, and the original is restored.
Scene: terminal.
Steps: `tools/demo-payments.sh scene config-change` (a scene of the full run, no rebuild and no restart).
Expected: PASS lines for: a payment before the change completes; the maker imports a changed `pay-limits` rule set as a draft (rule `LIM-FAST-PRESTIGE`, S$10 a day, new wording); the checker approves and the new version is in force; the next payment is `REJECTED LIMIT_EXCEEDED`, decided with the new version, with the new wording; the original version is published again with the same content hash; the same kind of payment completes; the git tree is unchanged. No Java, BPMN or TypeScript changes. Back-office screen for the approval: Approvals, as `op-checker`.

---

## Things to know before recording

1. Timing. The `demo-m5.sh` match check depends on the business date (follow-up #543). If check 23 fails between 00:00 and 08:00 Singapore time, rerun later.
2. `demo-m2.sh` writes `deploy/.env` with cooling-off on. `tools/demo-payments.sh reset` backs it up and starts from the defaults.
3. `fx-expiry` and `edda-request` wait up to about 2 minutes. Cut the wait in the video.
4. AT-15: the "approved with a limit" screen is only in the customer UI; `demo-m3.sh` checks 9 to 11 cover approval, alert and refusal after cancel.

---

## Recording plan

Phase 2 of #342. One MP4, `demos/payments/review.mp4`, at most 40 MB, in the repository as a normal file. No Git LFS.

| Step | What |
|---|---|
| Cards | `cards.md` gives the text. Render each card as an HTML page, then to PNG at 1440x900 with Playwright, 4 seconds each |
| UI scenes | Playwright at a viewport of 1440x900 with `recordVideo` at `{ width: 1440, height: 900 }`, one test per case, a caption banner naming the AT id. The app is http://localhost:8080 |
| Terminal scenes | Terminal capture (`asciinema rec`, then `agg` to GIF and `ffmpeg` to MP4) of the commands above. Show the expected PASS lines; cut waiting time (the scenes `fx-expiry` and `edda-request` wait up to about 2 minutes) |
| Order | Cut the clips back into AT-01 to AT-26 order from the three runs |
| Assembly | `ffmpeg` per clip: `-vf "fps=15,scale=1440:900:flags=lanczos,format=yuv420p" -c:v libx264 -preset slow -crf 30 -an`, then the concat demuxer with `-c copy -movflags +faststart` |
| Size check | `du -m demos/payments/review.mp4` must print 40 or less. If not, re-encode with `-crf 34` or `fps=10` |
| Commit | `review.mp4` and the small files under `demos/payments/recording/` only. Never the raw clips |

Chapter list (mm:ss for each card) goes in the report for the product owner.
