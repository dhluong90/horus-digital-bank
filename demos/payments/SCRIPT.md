# Payments demo script: AT-01 to AT-26

The step-by-step run of the 26 acceptance cases of the payments goal (the list is in #344; the goal is in `docs/roadmap-payments.md`). A person who never met the authors can replay it from a fresh clone. The same text drives the review video (see [Recording plan](#recording-plan)).

## Before you start

| Item | Value |
|---|---|
| Tools | JDK 25 (it brings `keytool`), Maven 3.9, Node 22, Docker with Compose v2, `curl`, `jq`, `openssl`, `python3` |
| Clone | `git clone https://github.com/dhluong90/horus-digital-bank && cd horus-digital-bank` |
| Customer app | http://localhost:8080 (one origin: app and API through the edge) |
| Customer | `satish`, password `Satish-demo-1`. Accounts: Everyday `100-200001-1` S$5,000.00, Savings S$10,000.00. Second customer: `rohan`, `Rohan-demo-1` |
| Step-up code | `246810` (demo verifier). The step-up sheet opens with "Approve with Face ID" and "Use a code instead". Tap "Use a code instead"; only then the field "Code" appears. Every "enter `246810`" below means: tap "Use a code instead", type the code, Confirm |
| Back office | http://localhost:8083. Operators `op-maker` / `Maker-demo-1` (maker) and `op-checker` / `Checker-demo-1` (checker). The scripts call the same operator API on `127.0.0.1:8082` (published for the demo only) |
| Simulated bank | Payment hub control API on `127.0.0.1:8092` (client `acl-demo`). Seeded payees: PayNow mobile `+6591112222` (registered name shown masked as `T** W** M***`); SGQR of Kopi Corner Pte Ltd, S$12.50 fixed |
| Edge rate limit | 10 commands (POST) a minute per caller. Name checks have their own limit: the app says "Too many tries" and to wait 52 seconds (the number varies). A `429 RATE_LIMITED` means wait the seconds it names and repeat |

Check the two tools the mTLS certificates need:

```
openssl version     # any OpenSSL or LibreSSL version line
keytool -help 2>&1 | head -1    # "Key and Certificate Management Tool"
```

If one is missing, `make demo-up` stops with: `make demo needs openssl and keytool on the PATH to make the dev mTLS certificates.` Install OpenSSL with your package manager (`brew install openssl`, `apt install openssl`); `keytool` comes with the JDK.

mTLS note. Services call each other over mutual TLS. `make demo-up` (which `tools/demo-payments.sh reset` calls) writes a throwaway CA and one certificate per service to `deploy/compose/tls/` (git-ignored) with `tools/gen-dev-mtls-certs.sh`. You do nothing else. The compose services run with `SPRING_PROFILES_ACTIVE=demo`, the profile that accepts these dev certificates; outside the demo profiles a service refuses to start with them. Optional proof: `tools/prove-mtls.sh` prints 8 `PASS` lines. Details: `docs/how-to/mtls-and-network-policy.md`.

Every run starts from a known state. The one command is:

```
tools/demo-payments.sh reset
```

Expected last lines: `PASS` lines for "Satish is signed in and holds his Everyday account", "op-maker and op-checker signed in", "the back office answers and names its client" and "the hub's simulator control API answers", then `RESULT: PASS`. It takes about 5 minutes the first time. Check the edge: `curl -s localhost:8080/actuator/health` returns `{"groups":["liveness","readiness"],"status":"UP"}`.

## Runs and order

Five runs, in this order. Some cases leave state that later cases cannot share. Never reorder inside a run. The video is cut back into AT order.

```mermaid
flowchart LR
  R1["R1 reset<br/>customer app by hand,<br/>repair and search screens"]:::client
  R1b["R1b reset<br/>customer scripts, AT-22, direct debit,<br/>limits and switches by hand"]:::client
  R2["R2 reset<br/>Money Lock,<br/>then a blocked customer"]:::host
  R3["R3 tools/demo-m2.sh<br/>controls, own fresh stack"]:::host
  R4["R4 reset<br/>scenes, m0, acl, m3, m4, m5,<br/>match screen, m6 last"]:::host
  R1 -- "R1 spent from Everyday and paid the same payees" --> R1b
  R1b -- "the lock needs Everyday at S$5,000.00" --> R2
  R2 -- "demo-m2 drops the volumes itself" --> R3
  R3 -- "Satish's own limit stays at S$30.00 for 24 hours" --> R4
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
```

| Run | Start with | Cases, in run order | Why it has its own stack |
|---|---|---|---|
| R1 | `tools/demo-payments.sh reset` | AT-01 to AT-06, AT-09 in the app; AT-19, AT-20 in the back office | The repair case of the seed data is still open |
| R1b | `tools/demo-payments.sh reset` | AT-03, AT-04, AT-05, AT-09 as scripts; AT-22; AT-15 in the app; AT-07, AT-08 on bills and AT-11 by hand | After R1, `demo-pay-proxy-qr.sh` stops at the repeat-payment warning and Everyday holds too little for AT-22 |
| R2 | `tools/demo-payments.sh reset` | AT-12; AT-11 in the app | `demo-money-lock.sh` needs Everyday at S$5,000.00 with no lock. The lock and the block it ends with would refuse later payments |
| R3 | `tools/demo-m2.sh` | AT-07, AT-08, AT-10, AT-11 as a script | It builds its own fresh stack (`down -v`) and takes 10 to 20 minutes |
| R4 | `tools/demo-payments.sh reset` | AT-13 to AT-18, AT-20 (match), AT-21, AT-23 to AT-26 | `demo-m6` moves the hub clock for good, so it runs last |

Leave 60 to 90 seconds between two cases that sign in as Satish, in the app or in a script. The edge allows 10 commands a minute per caller.

### Evidence

The [acceptance record](https://github.com/dhluong90/horus-digital-bank/blob/test/payments/mvp-acceptance-record/docs/acceptance/mvp-payments.md) names the commit of every result. The newest run is of 24 Dec 2026, on `main` at `92592b705b6ccfc154eab71d6c3301639372b0b2`.

- Result: not accepted yet. 21 of 26 cases pass. AT-11 fails on the screens (#650). AT-15, AT-17, AT-21 and AT-22 had no screen to use.
- Not every case was repeated on that commit. The others passed on `9be41e59` the same day.
- Scripts: `demo-m2` 55 PASS, `demo-m3` 31 PASS (on `0e9c4a04`); `demo-money-lock` 10 PASS, `demo-m4` 17 PASS, `demo-m5` 25 PASS, `scene all` 26 PASS (on `9be41e59`). None had a FAIL.

The "Expected" texts below say what should happen. They are not results. The final acceptance run updates this section.

## Scene types

- **Customer UI.** Browser at 1440x900 on http://localhost:8080. The payment screens are the Harbour design; reference shots are in `channels/customer-web/design/57-shots/` (for example `morning/1440x900-14-receipt.jpg`).
- **Back-office UI.** Browser at 1440x900 on http://localhost:8083. Sign in at Keycloak as `op-maker` or `op-checker` (use a private window for the second user). Screens: Repair `/repair`, Approvals `/approvals`, Limits `/limits`, Search `/search`, Match `/match`.
- **Terminal.** A shell in the repository root. "Section" means a heading the script prints, for example `== 2. Bank caps by channel`. A check is a `PASS:` or `FAIL:` line under it.

Every refusal in the app opens with the line "Nothing was sent", then a title in words, then the next step.

---

## R1. Customer app, repair and search (run after `tools/demo-payments.sh reset`)

Open http://localhost:8080. Sign in as `satish` / `Satish-demo-1` (fields "Username" and "Password", button "Log in").

### AT-01 Own transfer
Capability: the customer moves money between his own accounts and both balances change.
Scene: customer UI.
Steps:
1. Home shows Everyday S$5,000.00 and Savings S$10,000.00.
2. Pay, then "Between my accounts". Check From Everyday and To Savings. Continue.
3. Type `100` on the keypad. Review. The review reads "You are moving" S$100.00, Arrives instantly, Fee none. Tap "Move S$100.00".

Expected: "Moving S$100.00" shows Checked, Sent, Arrived as they happen, then the receipt without a refresh: "Moved" S$100.00 to Savings, rows Time, From, To, "Everyday now S$4,900.00" and "Savings now S$10,100.00". There is no Note row: the receipt shows one only when the payment carries a note. Done returns Home with the same balances. The hub settled the order and the balances are read from the core.

### AT-02 Pay another bank's account
Capability: the customer pays an account at another bank, confirms it with the code, and the receipt shows the hub's reference.
Scene: customer UI.
Steps:
1. Pay, then "To an account number". "Choose a bank": "DBS Bank Ltd". Account number `0123456789`. Continue. "Name on the account" `Lim Mei Ling`. Continue.
2. Type `120`. Review shows "New payee. We will ask you to confirm it is you." "Send S$120.00".
3. "Confirm it's you" opens: an account number that is not a saved payee is new each time. Enter `246810`.

Expected: the screen reads "Sent" to Lim Mei Ling, with rows Time, Bank, Account and From, and "Save Lim Mei Ling as a payee". A moment after "Sent" a "Bank reference" row appears with the hub reference, for example `HUB-20261224-000002`. Everyday falls by S$120.00.

### AT-03 PayNow proxy with name check
Capability: the customer sees the registered name, masked, before he confirms; an unknown mobile is refused in words.
Scene: customer UI.
Steps:
1. Pay, then PayNow. Mobile `91112222`. "Check the name".
2. Read the name. Continue, type `25`, Review, "Send S$25.00". Enter `246810`: a PayNow number that is not a saved payee is new each time.
3. Back to PayNow. Mobile `80000000` (not in the directory). "Check the name".

Expected: step 1 shows `T** W** M***` and the masked number. The payment settles ("Sent"). Step 3 shows "That number is not on PayNow" and "No one has linked it for PayNow. Check it with them, or pay their account number." There is no name and no way to continue; the buttons are "Change the number" and "Back to home".

Terminal proof (in R1b): `tools/demo-pay-proxy-qr.sh`. It checks the PayNow name and pays S$25.00 to `+6591112222`. Then it checks the SGQR, pays S$12.50, reads back type `SGQR`, and shows a different amount `REJECTED QR_AMOUNT_MISMATCH`.

### AT-04 SGQR
Capability: a merchant QR fixes the payee and the amount.
Scene: customer UI.
Steps:
1. Pay, then "Scan or paste a QR". Paste into "QR code text":
   `00020101021226370009SG.PAYNOW010120210201912345K03010520400005303702540512.505802SG5919KOPI CORNER PTE LTD6009Singapore63044A40`
2. "Read the code".
3. Continue. "Send S$12.50". Enter `246810`: a scanned code always asks for it.

Expected: the merchant name Kopi Corner Pte Ltd is shown, with "The code sets this amount." The amount cannot be edited. The payment settles ("Sent"). No "Save as payee" link appears. The terminal run (AT-03) also shows a different amount refused with `QR_AMOUNT_MISMATCH`.

### AT-05 Payees and first-payment step-up
Capability: the first payment to a saved payee asks "Confirm it's you"; the second does not.
Scene: customer UI.
Steps:
1. Payees, "Add a payee". Name `Rohan at DBS`, bank "DBS Bank Ltd", account `5550001112`. Save payee. Enter `246810` (see the step-up code row).
2. Pay that payee S$30.00. Review shows "New payee. We will ask you to confirm it is you." Send. Enter `246810`.
3. Pay the same payee S$31.00. Send.

Expected: the first payment asks for the code and ends "Sent". The second ends "Sent" with no code step. (Use a different amount in step 3 so the repeat-payment warning does not interrupt.)

Terminal proof (in R1b): `tools/demo-step-up.sh`. A S$1,000.00 payment to Lim Mei Ling waits in `PENDING_AUTH`, is confirmed with the demo code and is sent. The same payment left unconfirmed ends `REJECTED STEP_UP_EXPIRED` and releases the daily limit.

### AT-06 PayNow registration
Capability: the customer links his mobile so others can pay him, and removes it again.
Scene: customer UI, two sessions.
Steps:
1. As satish: Profile, "Receive with PayNow". "Nothing linked yet." Enter `91234567` in "Your mobile number or NRIC" (this is Satish's own number; any other number is refused "This is not your number"). "Link it", then enter `246810`.
2. See "PayNow is linked". Done. The page shows `Mobile ****4567`.
3. In a second private window sign in as `rohan` / `Rohan-demo-1`. Pay, PayNow, mobile `91234567`, "Check the name".
4. As rohan continue, type `5`, Review, send, enter `246810`. The receipt reads "Sent" to the masked name, with the row PayNow `*******4567`. Then as satish Home: Everyday rises by S$5.00. No on-us PayNow number is seeded (issue #611), so this works only after step 2.
5. As satish: "Remove link". The page "Remove this link?" opens; press "Remove link" again. There is no step-up.
6. As rohan: check the same number again.

Expected: step 3 shows Satish's masked name. After step 5 the page reads "Nothing linked yet." Step 6 finds no registered name: "That number is not on PayNow", with "Change the number" and "Back to home".

### AT-09 Step-up and signing
Capability: a large payment is signed by the customer; a token signed for one amount is refused for another.
Scene: customer UI, then terminal.
Steps (UI):
1. Pay, "To an account number", DBS Bank Ltd, `0123456789`, `Lim Mei Ling`, type `3000`, Review, "Send S$3,000.00".
2. The sheet "Approve this payment" shows Amount S$3,000.00 and To Lim Mei Ling, and the text "Your approval covers these details." Tap "Use a code instead", enter Code `246810`, Confirm.

Expected (UI): the order ends "Sent". The sheet shows no reason for the check (no word about scam or risk).

Sign step, terminal: `tools/demo-step-up.sh` (see AT-05) shows the sign step on a S$1,000.00 order.

Changed amount: a domestic order has no amend operation and the sign step uses the amount stored on the order. The proof is one test:

```
mvn -q -pl services/payments test -Dtest='OrderV2SignApiTest#aTokenSignedForOneAmountIsRefusedForAnOrderOfAnotherAmount'
```

Expected (changed amount): the test passes. A token signed for S$1,000.00 is refused `422 STEP_UP_INVALID` for an order of S$3,100.00, the order stays `PENDING_AUTH` and nothing is sent. The overseas version, `409 CASE_CHANGED`, is in `tools/demo-m6.sh` step 4 (R4, AT-21).

### AT-19 Repair with four eyes
Capability: an UNKNOWN payment is resolved with hub evidence by one operator and approved by a second.
Scene: back-office UI. The terminal version is `tools/demo-m5.sh`, section "1 to 8", in R4.
Steps:
1. Sign in as `op-checker`. Open "Repair queue" and the S$250.00 case (payment `pmt_01JD0000000000000000SEED01`). There is no "Claim this case" button for a checker.
2. In a private window sign in as `op-maker`. Open the same case. "Claim this case".
3. Pick "Resolve as failed". Under "Reason" pick "The hub never received it". "Send for approval". It is refused: "The hub answer does not support this choice. Check the hub again or pick another."
4. "Check the hub". The page shows that the hub has no record of this payment. Reload the page.
5. Pick "Release the money". "Send for approval" stays disabled until a reason is picked. Pick "Released by operations". In "Note for the checker" type `Hub has no record of it.` "Send for approval".
6. Still as `op-maker`, open Approvals and the request. There is no "Approve" button.
7. As `op-checker`, open Approvals and the request. Read "What changes" and the reason. "Approve".

Expected: step 7 shows "Approved. Two people agreed." The case is closed, the payment is `FAILED` with reason `OPERATOR_RELEASED`, and nothing is sent to the hub. The seed case resolves once, so do not run `demo-m5.sh` on this stack.

### AT-20 Search and trace
Capability: an operator finds a payment, reads each step with rule versions, and exports evidence with a reason and masked names.
Scene: back-office UI. The match screen is in R4.
Steps:
1. As `op-maker` open "Search and trace". In "Reference" type the full id `pmt_01JD0000000000000000SEED01` (a part of it finds nothing). "Search".
2. Open the result, then "Open the trace". Read the steps.
3. "Export evidence". Under "Reason" pick "Audit request". "Download the file".

Expected: the trace lists the steps in time order, including the repair of AT-19. The evidence file has masked names, the reason and a "Fingerprint". The two rule decisions carry their rule set and version: `payment-screening` version 7 and `payment-limits` version 4.

---

## R1b. Scripts, AT-22, direct debit, limits and switches (run after a second `tools/demo-payments.sh reset`)

Run in this order:

1. `tools/demo-pay-proxy-qr.sh` (AT-03, AT-04). It ends with three `OK:` lines. Wait 90 seconds.
2. `tools/demo-step-up.sh` (AT-05, AT-09). It ends with two `OK:` lines. The second one waits 330 seconds for the approval to run out. Wait 90 seconds after it.
3. AT-22, then AT-15 in the app, then AT-07, the limits on bills and AT-11 by hand, as below.

To shorten the 330 seconds, start the stack with `STEP_UP_TIMEOUT=PT20S tools/demo-payments.sh reset` and run the script with `STEP_UP_WAIT=60`. Every payment approval on that stack then runs out after 20 seconds.

### AT-22 New type by configuration
Capability: a payment type that exists only as configuration is offered and paid like any other, with its own limits and wording.
Scene: terminal, then customer UI.
Steps:
1. Sign in and list the methods:
   ```
   curl -s -c /tmp/jar -H 'Content-Type: application/json' \
     -d '{"username":"satish","password":"Satish-demo-1"}' localhost:8080/v1/sessions -o /dev/null -w '%{http_code}\n'
   curl -s -b /tmp/jar localhost:8080/v1/payments/methods | jq -c '.data[] | {type, available}'
   ```
2. The change itself (the five files of `docs/how-to/add-a-payment-type.md`) and its checks:
   ```
   tools/apply-profile.sh --check profiles/bank-a/profile.yaml
   tools/apply-profile.sh --emit-audit profiles/bank-a/profile.yaml
   ```
3. Show `SG_FAMILY_ALLOWANCE` in `profiles/bank-a/profile.yaml` and the row `LIM-FAMILY-ALLOWANCE` in `process/payment-process/src/main/resources/rules/pay-limits.yaml` (S$500.00 a payment, S$2,000.00 a day).
4. Define a helper that name-checks `+6591112222` and pays it with the family allowance type (the same calls as `tools/demo-pay-proxy-qr.sh`, step 1, with the type changed), confirms it with the code when the payment waits for it, then reads the payment back:
   ```
   from=$(curl -s -b /tmp/jar localhost:8080/v1/accounts | jq -r '.data[] | select(.name=="Everyday") | .accountId')
   cmd() { curl -s -b /tmp/jar -H 'Content-Type: application/json' -H "Idempotency-Key: fa-su-$RANDOM$RANDOM" -d "$2" "localhost:8080/v1/payments/$1"; }
   fa() { # amount in cents -> the payment read back after about 10 seconds
     lk=$(curl -s -b /tmp/jar -H 'Content-Type: application/json' -H "Idempotency-Key: fa-lk-$1-$RANDOM" \
       -d '{"method":"PAYNOW_MOBILE","value":"+6591112222"}' localhost:8080/v1/payments/proxy-lookups | jq -r .lookupId)
     id=$(curl -s -b /tmp/jar -H 'Content-Type: application/json' -H "Idempotency-Key: fa-$1-$RANDOM" \
       -d "{\"type\":\"FAMILY_ALLOWANCE\",\"fromAccountId\":\"$from\",\"lookupId\":\"$lk\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":$1}}" \
       localhost:8080/v1/payments | jq -r .paymentId)
     sleep 5
     if [ "$(curl -s -b /tmp/jar localhost:8080/v1/payments/$id | jq -r .status)" = PENDING_AUTH ]; then   # +6591112222 is not a saved payee
       ch=$(cmd step-ups "{\"action\":\"PAYMENT_ORDER_SIGN\",\"method\":\"PASSKEY\",\"binding\":{\"paymentId\":\"$id\"}}" | jq -r .challengeId)
       tok=$(cmd "step-ups/$ch/verify" '{"proof":"246810"}' | jq -r .stepUpToken)
       cmd "$id/step-up" "{\"stepUpToken\":\"$tok\"}" >/dev/null; sleep 5
     fi
     curl -s -b /tmp/jar localhost:8080/v1/payments/$id | jq -c '{status,type,channelType,reasonCode,reasonMessage}'
   }
   fa 50000
   ```
5. Over the per-payment limit, then under it. A call that is paid makes five commands and the edge allows 10 a minute, so wait between them:
   ```
   sleep 60; fa 60000; fa 40000
   ```
6. Over the daily limit. Use a different amount each time (the same amount twice to one payee is held for confirmation). S$500.00 and S$400.00 are paid; two more bring the day to S$1,870.00; the third is refused:
   ```
   sleep 60; fa 49000; sleep 60; fa 48000; sleep 60; fa 47000
   ```
7. Customer UI: wait 60 seconds, then sign in as `satish`. Pay, "Family allowance". Enter mobile `91112222`, "Check the name", "Continue", S$600, "Review", "Send S$600.00".
8. Start again from Pay, "Family allowance", with S$100, and enter `246810`. Then open the payment in Activity.

Expected:
- Step 1 prints `201`, then seven lines ending with `{"type":"FAMILY_ALLOWANCE","available":true}`.
- Step 2: `--check` passes; `--emit-audit` prints one `profile.applied.v1` event with the profile version, the SHA-256 of the file and the payment types.
- Step 4: `COMPLETED` with `type: PAYNOW_PROXY` and `channelType: FAMILY_ALLOWANCE`.
- Step 5: S$600.00 is `REJECTED PER_PAYMENT_LIMIT_EXCEEDED` ("This payment is over the per-payment limit for this type of payment. No money moved. Lower the amount."); S$400.00 is `COMPLETED`.
- Step 6: S$490.00 and S$480.00 are `COMPLETED`. S$470.00 is `REJECTED LIMIT_EXCEEDED` with "This payment is over your daily limit of SGD 2,000.00 for this type of payment. You have SGD 130.00 left today. No money moved."
- Step 7: the screens are titled "Family allowance". The payment is refused as above the limit for one payment. Nothing is sent.
- Step 8: S$100.00 is sent (S$130.00 was left today). Activity names the payment "Family allowance".

The type runs through the same process as every other PayNow payment.

### AT-15 Direct debit, in the app
Capability: the customer approves a direct debit with a limit. The debit, the alert and the refusal after cancel are in R4.
Scene: terminal, then customer UI.
Steps:
1. Terminal: `tools/demo-payments.sh scene edda-request`. It leaves one request open. Wait 75 seconds, or the approval can meet the edge limit. The app then reads "Too many tries" and "This try did not go through. Wait 46 seconds, then try again." When the wait is over, "Try again" sends the approval with no second code.
2. Customer UI: sign in as `satish`.
3. Pay, "Direct debits", then the request of Harbour Life Insurance. Read "Most each time" S$300.00.
4. "Approve". Enter `246810`.

Expected: "Direct debit approved", then "Harbour Life Insurance can collect up to S$300.00 each time."

### AT-07 Bank cap by four eyes, by hand
Capability: a cap set by one operator and approved by a second refuses the next payment above it.
Scene: back-office UI, then customer UI. The script version, with one cap per channel, is in R3.
Starting state: no bank cap is in force on this stack. "Limits and switches" shows "No bank limit is set".
Steps:
1. As `op-maker` open "Limits and switches", "Change a limit". Fill in the form, then "Send for approval":

   | Field | Value |
   |---|---|
   | Payment type | Pay Anyone (any kind) |
   | Daily limit | `5000` |
   | Limit for one payment | `200` |
   | Reason | `Demo: lower the cap` |

   The form has no channel choice (#606). The cap applies to all channels.
2. Still as `op-maker`, open Approvals and the request. There is no "Approve" button, only "You asked for this, so another person must approve it."
3. In a private window, as `op-checker`, open Approvals and the request. "What changes" reads "No bank cap" before, S$5,000.00 and S$200.00 after. "Approve".
4. As `op-maker` open "Limits and switches". The cap is listed with channel "All channels".
5. Wait 60 seconds. As `satish` in the customer app: Pay, "To an account number", "DBS Bank Ltd", `0123456789`, Continue, `Lim Mei Ling`, Continue. Type `250`, Review, "Send S$250.00".
6. "Back to home". Pay the same account S$15.00.

Expected: step 3 shows "Approved. Two people agreed." Step 5 opens "Nothing was sent" and Everyday does not change. Step 6 ends "Sent". The refusal of step 5 reads "S$250 is above your limit for one payment. You can send up to S$200 in one payment." and offers "Send S$200 now".

Keep the daily limit at `5000`. `demo-step-up.sh` already sent S$1,000.00 today, so a daily limit of S$200.00 would refuse the S$15.00 too.

### AT-08 and AT-07 Limits on bills, by hand
Capability: a limit on bills holds when a bill is paid, whether the customer or the bank set it. Bills do not use up the limit for transfers between own accounts.
Scene: customer UI, then back-office UI. Leave 60 to 90 seconds between two sign-ins of the same customer.
Steps, the customer's own limit:
1. As `rohan` / `Rohan-demo-1`: Profile, "Limits", "Bills". Type `10`. "Save limit". It reads "Your new limit is set".
2. Pay, "Pay a bill", "SP Services". Reference `1234567890`. Continue. Type `20`, Review, "Pay S$20.00".

Steps, the bank's limit:
3. As `op-maker` open "Limits and switches", "Change a limit". Payment type "Bill payment", daily limit `5000`, limit for one payment `10`, reason `Demo: lower the cap`. "Send for approval". As `op-checker` open Approvals and the request. "Approve".
4. As `satish` pay SP Services a bill of S$20.00, as in step 2.
5. "Back to home". Pay the same bill with S$9.00.
6. Profile, "Limits".

Expected: step 2 opens "Nothing was sent" and Rohan's Everyday does not change. Step 4 opens "Nothing was sent", "S$20 is above your limit for one payment" and "You can send up to S$10 in one payment." Step 5 ends "Paid". In step 6 Bills reads "S$9.00 used today".

### AT-11 Switch off a payment type, on the screens
Capability: two operators stop a payment type; the next payment of that type is refused.
Scene: back-office UI, then customer UI. Run it last on this stack.

**Needs the fix of #650 on `main`.** Without it the form offers "Pay Anyone", and the customer's payment still goes through. Until then, show the kill switch with `tools/demo-m2.sh` section 6 (R3).

Steps:
1. As `op-maker` open "Limits and switches", "Stop or resume". Payment type "Pay Anyone to an account", "Stop this payment type", reason `Demo: stop this payment type`. "Ask to stop".
2. As `op-checker` open Approvals and the request. "Approve".
3. As `op-maker` open "Limits and switches". "Payment switches" lists "Pay Anyone to an account" as stopped.
4. As `satish`: Pay, "To an account number", "DBS Bank Ltd", `0123456789`, Continue, `Lim Mei Ling`, Continue. Type `16`, Review, "Send S$16.00".
5. Repeat steps 1 and 2 with "Resume this payment type" and "Ask to resume". Then repeat step 4.

Expected: step 4 opens "Nothing was sent" and Everyday does not change. In step 5 the same payment is sent, once.

---

## R2. Money Lock and a blocked customer (run after a third `tools/demo-payments.sh reset`)

### AT-12 Money Lock
Capability: locked funds cannot be sent; unlocking needs step-up and a wait.
Scene: terminal, then customer UI.
Steps:
1. Terminal, straight after the reset: `tools/demo-money-lock.sh`.
2. Customer UI: sign in as `satish`. Home shows Everyday S$4,990.00 (the script paid S$10.00).
3. Profile, "Money Lock". Read the page.
4. Pay, then "Between my accounts". From Everyday, To Savings, Continue. Type `2500`. Review. "Move S$2,500.00".

Expected:
- Step 1 prints 10 `PASS` lines and `RESULT: PASS`: the lock is `201 LOCKED` for S$3,000.00; availability reads balance S$5,000.00 and available S$2,000.00; S$10.00 completes; a payment above what is left is `REJECTED FUNDS_LOCKED` with "This payment needs money you have locked. No money moved. Lower the amount or unlock the money first."; unlock without step-up is `422 STEP_UP_REQUIRED`; with step-up it is `200 UNLOCKING`, 48 hours away, and the money stays locked.
- Step 3: "Money Lock is on", rows Everyday S$4,990.00, Locked S$3,000.00, Available S$1,990.00, then "It unlocks on" a date and time 48 hours after the script ran (for example "25 Dec, 7:00 pm") and "Until then it stays locked." The words "Unlock requested" do not appear. The wait itself is not shown running.
- Step 4: the refusal reads "Nothing was sent", then "Some of your money is locked" and "Locked money cannot be sent.", with rows Everyday S$4,990.00, Locked S$3,000.00, Available S$1,990.00, and two buttons: "Change amount" and "Open Money Lock". No money moves.

Do not lock money in the app before step 1: the script would stop at `409 MONEY_LOCK_ALREADY_ON`. The script shows the lock; the app shows its result.

### AT-11 Paused payment, in the app
Capability: two operators block a customer; his next payment is refused with no reason given.
Scene: terminal, then customer UI. The kill switch and screening are in R3.
Steps:
1. Terminal: `op-maker` proposes a block of Satish for one hour and `op-checker` approves it. The back office has no form for a block, so this uses the operator API:
   ```
   bash -c 'source tools/demo-lib.sh; tokens
   op "$maker" POST /api/v1/payment-blocks "{\"partyId\":\"C-1001\",\"reason\":\"Demo: customer block\",\"lapseAfterSeconds\":3600}" >/dev/null
   id="$(jq -r .blockId <<<"$body")"; tag="$(etag "$checker" "/api/v1/payment-blocks/$id")"
   op "$checker" POST "/api/v1/payment-blocks/$id:approve" "" -H "If-Match: $tag" >/dev/null
   echo "$http $(jq -r .status <<<"$body")"'
   ```
   It prints `200 APPROVED`.
2. Wait 60 seconds. As `satish`: Pay, "Between my accounts", Continue. Type `15`, Review, "Move S$15.00".

Expected: "Nothing was sent", then "We could not move it", then "The payment could not be completed. No money moved. Please contact us if you need help.", with two buttons, "Change amount" and "Back to home". Everyday stays S$4,990.00. R3 drops this stack, so there is nothing to undo.

---

## R3. Controls (run `tools/demo-m2.sh`)

One command runs every control on its own fresh stack and prints one PASS or FAIL line per check. Expected end: `== Result: 55 PASS, 0 FAIL`. The sections print in the order 0, 1, 2, 4, 5, 6, 3, 7. Do not pay by hand on this stack afterwards: Satish's own limit stays at S$30.00 for 24 hours.

### AT-07 Bank cap by channel
Capability: the stricter of the channel cap and the cap for all channels wins; only a checker approves.
Scene: terminal, then one back-office screen. The steps by hand are in R1b.
Steps:
1. Read section 2.
2. As `op-maker` open "Limits and switches". Read the "Channel" column of "Bank limits in force".

Expected: the script caps one payment at S$500.00 for all channels, S$200.00 for web and S$100.00 for mobile. A maker cannot approve a cap (`403 FORBIDDEN`), and no new cap holds before approval. After approval S$250.00 on the web is `REJECTED PER_PAYMENT_LIMIT_EXCEEDED`. Step 2 shows three rows: All channels, Web, Mobile.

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
Capability: a maker asks to switch a payment type off and a checker approves; a screening hit refuses or holds the order.
Scene: terminal.
Steps: read section 6 (kill switch and operator block) and section 5 (screening).
Expected: the maker proposes `SG_FAST_ACCOUNT` off; nothing changes until `op-checker` approves; then `REJECTED PAYMENT_TYPE_SUSPENDED`. Switching it back on needs both. A true screening hit ends `REJECTED PAYMENT_DECLINED` with no reason shown; a possible hit stays `PENDING`, held for review. The same refusal in the app is in R2.

---

## R4. Status, repair, overseas, faults (run after a fourth `tools/demo-payments.sh reset`)

Run these commands one at a time, in this order. Wait 60 seconds between them.

| Order | Command | Cases |
|---|---|---|
| 1 | `tools/demo-payments.sh reset` | |
| 2 | `tools/demo-payments.sh scene all` | AT-24, AT-25, AT-26, AT-18, AT-15 (request), AT-21 (expired rate), AT-23 |
| 3 | Customer app | AT-18 screens |
| 4 | `tools/demo-m0.sh` | AT-16, lost answer |
| 5 | `tools/demo-acl.sh` | AT-16, lost answer at the hub |
| 6 | `tools/demo-m3.sh` | AT-13, AT-14, AT-15 |
| 7 | `tools/demo-m4.sh` | AT-16 pending, AT-17, AT-18 |
| 8 | `tools/demo-m5.sh` | AT-19, AT-20 |
| 9 | Back office, "Match with the hub" | AT-20 match screen |
| 10 | `tools/demo-m6.sh` | AT-21. Always last: it moves the hub clock two days ahead for good |

Expected end: `RESULT: PASS` for commands 1, 2, 6, 7 and 8. The scripts `demo-m0`, `demo-acl` and `demo-m6` print `OK:` lines and stop with `FAIL:` at the first problem.

`tools/demo-payments.sh full` runs the reset, the scenes and `demo-m3` to `demo-m6` in one go. It leaves out `demo-m0` and `demo-acl`, so it does not show the lost answer of AT-16, and there is no stop for the screens.

### AT-13 Bill payment
Capability: the customer pays a utility bill and the bank's own card; a wrong reference is refused before it is sent.
Scene: terminal (the customer screen is Pay, "Pay a bill").
Steps: run `tools/demo-m3.sh`. Read sections "1 and 2" and "3".
Expected: a SINGTEL bill with reference `SG20261234` is `COMPLETED`. The bank's own card is paid. A wrong reference is refused in plain words and nothing is sent. The script ends `31 checks: 31 PASS, 0 FAIL` and `RESULT: PASS`.

### AT-14 Scheduled and recurring
Capability: a scheduled payment re-checks everything on its day; a monthly plan makes orders and one can be skipped.
Scene: terminal, then the customer app.
Steps:
1. In the same output read sections "4" to "8".
2. In the app, open "Payees", choose a saved payee with an account number and press "Pay". Enter S$50.00.
3. Press "Today", choose "On a date" and a day of next month. Press "Repeat", choose "Every month", and go back with "Done".
4. Press "Review", then "Schedule S$50.00". Enter the code if the app asks for it.
5. Press "See upcoming payments" and open the plan. Skip the next payment, then press "Stop this plan" and "Stop payments".

Expected:
- Step 1: a payment dated on a Saturday waits (`PENDING` with `scheduledFor`) and moves to a business day. On its day it is refused because the cap was lowered in between. The customer cancels a scheduled payment. A repeating plan makes a standing instruction and a first order; skip, lower the amount and stop all work. The cap is raised again, so the stack is left as found.
- Step 4: the app says "Scheduled" and the day, never "Sent". A code is asked for a new payee and from S$1,000.00, now and not on the day.
- Step 5: Upcoming shows the plan with the payee's name, or the last digits of the account when the bank has no name. After the skip it shows the day of the following month, or the next working day. After the stop the plan is gone.
- PayNow, QR, own-account and overseas payments show no "Today" row: they cannot be scheduled in the app yet.

### AT-15 GIRO / eDDA
Capability: the customer approves a direct debit with a limit, is alerted to a debit, and a debit after cancel is refused.
Scene: terminal.
Steps: in the same output read section "9 to 11". Approval in the app is in R1b.
Expected: the biller's request reaches Satish as `PENDING_APPROVAL`; he approves with step-up. A debit under the mandate arrives as an advice, shows under the direct debit and raises an alert. After cancel the next debit is refused.

### AT-16 Status always known
Capability: while the hub has not answered, the customer is told so, then sees the real outcome; the order is never sent twice.
Scene: terminal.
Steps:
1. Lost answer: `tools/demo-m0.sh`. Read the line `OK: 3 lost`. Run it after `scene all` and before `demo-m6.sh`.
2. The same at the hub: `tools/demo-acl.sh`. Read the line that ends `lost its push, the query says ACSC final=true`.
3. Pending, then sent: `tools/demo-m4.sh`, section "1 and 2".

Expected:
- Step 1: `OK: 3 lost ... COMPLETED by a status query after <n> s`. The hub never pushes the answer. The bank asks once and does not send the order again.
- Step 2: the hub holds the final status although it never pushed it.
- Step 3: the receipt says the receiving bank has not confirmed the payment and not to pay again. When the hub's window closes, the receipt reads "Sent".

### AT-17 Recall and return
Capability: the customer asks for a settled payment back; an operator approves; the hub returns it and the customer is alerted.
Scene: terminal (the customer screen is the payment's receipt, "Ask for it back").
Steps: in the output of `tools/demo-m4.sh` read section "3 to 7".
Expected: the recall (reason `MISTAKE`) is `201`, case `REQUESTED`. An operator approves and the hub accepts. The order becomes `RETURNED` once, one `RETURN` entry sits next to the debit, the customer gets `PAYMENT_RETURNED`, and the receipt says so in words.

### AT-18 Money received
Capability: money arriving from another bank alerts the customer and shows in his activity.
Scene: terminal, then customer UI.
Steps:
1. In the output of `scene all` read the scene `inbound-credit`. `tools/demo-m4.sh`, section "8 to 10", also sends the same hub message twice.
2. Customer UI: sign in as `satish`. Open "Alerts", then "Activity".

Expected: the hub accepts the credit advice (`202`); one `CREDIT_RECEIVED` alert; the sender's name is masked (`T** W*** M***`). The same hub message again adds no second alert. The app shows "Money received" with the masked sender in both places. "Alerts" also shows "It came back" from AT-26.

### AT-20 Match (planted mismatch)
Capability: a match run lists matched, mismatched and missing orders, is idempotent for the day, opens a repair case for a mismatch and changes no order.
Scene: terminal, then back-office UI.
Steps:
1. `tools/demo-m5.sh`. Section "1 to 8" repairs the seed case (AT-19), "9 to 12" is search, trace and evidence, "13 to 15" is the match.
2. As `op-maker` at http://localhost:8083 open "Match with the hub". Pick today's run in the list, then the S$250.00 line.

Expected: the trace carries rule set and version on each decision. The match run lists the differences, and a second run for the day is the same run. On the screen the S$250.00 line reads "Differs": we show "Failed", the hub shows "Settled", with a button "Open the repair case". The S$77.00 line reads "Missing on our side". No order changed. The seed case resolves once, so a second `demo-m5.sh` needs a reset.

### AT-21 Overseas
Capability: a SWIFT payment shows the firm rate and fees first; an expired quote is refused; PayNow India stops at the cap.
Scene: terminal (screens: Pay, overseas).
Steps: `tools/demo-m6.sh`, last of all. The expired rate is also the scene `fx-expiry` in `scene all` (about 2 minutes of waiting).
Expected: a firm quote for USD 1,000.00 shows the fee for OUR, SHA and BEN. A PayNow India quote shows the corridor cap (demo value S$1,000.00); a larger one is refused `CORRIDOR_CAP_EXCEEDED`. The beneficiary is shown masked; signing a stale view is `409 CASE_CHANGED`. A lapsed rate ends `REJECTED FX_QUOTE_EXPIRED` with the words "The rate has run out". Tracking moves from Sent to Credited as the hub clock moves. Corridor caps and fees are demo values.

### AT-24 Fault: no hub answer
Capability: the hub never answers; the order does not read "sent" and goes to repair.
Scene: terminal.
Steps: in the output of `scene all` read the scene `no-answer`. Alone: `tools/demo-payments.sh scene no-answer`.
Expected: PASS "the customer is not told it was sent" (status `PENDING`, `PROCESSING`, `UNKNOWN` or `IN_PROGRESS`) and PASS "the payment lands in the repair queue" with a `caseId`.

### AT-25 Fault: hub reject
Capability: the hub rejects the order and the customer is told in plain words.
Scene: terminal.
Steps: in the output of `scene all` read the scene `hub-reject`. Alone: `tools/demo-payments.sh scene hub-reject`.
Expected: PASS "the customer sees the payment rejected": `REJECTED` with `reasonCode` and `reasonMessage` for the hub's reason `AM04`.

### AT-26 Fault: return after settle
Capability: a settled payment is returned on a fresh order; the customer is alerted and the receipt says so.
Scene: terminal.
Steps: in the output of `scene all` read the scene `return-after-settle`. Alone: `tools/demo-payments.sh scene return-after-settle`.
Expected: three PASS lines: one `RETURN` entry is booked; one `PAYMENT_RETURNED` alert; the receipt reads "It came back".

### AT-23 Changed type by configuration
Capability: a payment type's limit and wording change at run time by a maker and a checker, the next payment follows, and the original is restored.
Scene: terminal.
Steps: in the output of `scene all` read the scene `config-change`. Alone: `tools/demo-payments.sh scene config-change`. There is no rebuild and no restart.
Expected: PASS lines for: a payment before the change completes; the maker imports a changed `pay-limits` rule set as a draft (rule `LIM-FAST-PRESTIGE`, daily limit lowered to S$10, nothing else changed); the checker approves and the new version is in force; the next payment is `REJECTED LIMIT_EXCEEDED`, decided with the new version, and the customer reads "This payment is over your daily limit of SGD 10.00 for this type of payment. You have SGD 0.00 left today. No money moved."; the original version is published again with the same content hash; the same kind of payment completes; the git tree is unchanged. No Java, BPMN or TypeScript changes. The scene makes and approves this change through the rule cockpit API on `127.0.0.1:8081`, as `maker` and `checker`. It does not appear in the back office.

---

## Things to know before recording

1. The scene `fx-expiry` waits about 2 minutes and `demo-step-up.sh` 330 seconds. Cut the wait in the video.
2. Right after a reset, Keycloak may still be starting. A call then answers `503 IDENTITY_UNAVAILABLE` with `Retry-After`; wait that many seconds and repeat. A bad token is still `401`.
3. Never run `tools/demo-money-lock.sh`, `tools/demo-m5.sh` or `tools/demo-m6.sh` twice on one stack. Reset first.
4. `tools/demo-payments.sh reset` moves your own `deploy/.env` to `deploy/.env.bak-<time>` and starts from the defaults.

---

## Recording plan

Phase 2 of #342. One MP4, `demos/payments/review.mp4`, at most 40 MB, in the repository as a normal file. No Git LFS.

| Step | What |
|---|---|
| Cards | `cards.md` gives the text. Render each card as an HTML page, then to PNG at 1440x900 with Playwright, 4 seconds each |
| UI scenes | Playwright at a viewport of 1440x900 with `recordVideo` at `{ width: 1440, height: 900 }`, one test per case, a caption banner naming the AT id. The app is http://localhost:8080 |
| Terminal scenes | Terminal capture (`asciinema rec`, then `agg` to GIF and `ffmpeg` to MP4) of the commands above. Show the expected PASS lines; cut waiting time (see "Things to know") |
| Order | Cut the clips back into AT-01 to AT-26 order from the five runs |
| Assembly | `ffmpeg` per clip: `-vf "fps=15,scale=1440:900:flags=lanczos,format=yuv420p" -c:v libx264 -preset slow -crf 30 -an`, then the concat demuxer with `-c copy -movflags +faststart` |
| Size check | `du -m demos/payments/review.mp4` must print 40 or less. If not, re-encode with `-crf 34` or `fps=10` |
| Commit | `review.mp4` and the small files under `demos/payments/recording/` only. Never the raw clips |

Chapter list (mm:ss for each card) goes in the report for the product owner.
