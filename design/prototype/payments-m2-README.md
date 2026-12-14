# Limits and protection: M2 payment screens

A clickable prototype of the M2 customer screens in the Harbour Bank app. It follows on from the M1 pay-anyone prototype ([payments-m1.html](payments-m1.html)) and uses the same shell, tokens and components. It covers:

- own daily limits: view, lower, raise with a waiting period
- step-up and signing
- the repeat-payment warning and second confirm
- the call-back hold
- the new-device refusal (payments open again after a short wait)
- Money Lock: lock an amount, unlock by step-up and a wait

**Status:** third round: the review fixes of Mỹ, An and Kiến are applied on top of Mai's answers on #307 (D-101 to D-105). Needs the review of Kiến and An, then the design critique sign-off before the customer app issue starts.

## How to open it

Open [payments-m2.html](payments-m2.html) in a browser. One file, no build step, loads only Google Fonts.

- On a desktop the app sits in a 390 by 844 phone frame. The left list groups the 37 screens by journey. The switch on the right sets what the server decides next.
- On a phone (560px wide or less) the app fills the screen.
- Data is held in memory. **Start again from log in** resets it.

The limits and Money Lock are real in the prototype, not scripted:

| To see | Do this |
|---|---|
| Over your limit | Profile, Limits, lower PayNow to S$200.00. Pay Ben L*** S$250.00. |
| Higher limit not active | Raise PayNow to S$3,000.00 (Face ID), then pay Ben L*** S$250.00 |
| Funds locked | Profile, Money Lock, lock S$5,000.00. Pay Ben L*** S$1,500.00. |
| Step-up | Pay a new payee, or S$1,000.00 or more |
| Signing | Pay S$3,000.00 or more |
| Repeat warning, call-back hold, check not passed, changed after approval | **Next payment** switch, then pay Ben L*** |

The step-up and signing values are examples. The server decides, and the product owner sets the real values in the rule sets (#301).

## The journey

Every screen is reached from Log in, through Home or the Profile tab. Payments go through the M1 pay screens (Pay, Amount, Review, Sending, Arrived).

```mermaid
flowchart LR
  L["Log in"]:::client --> H["Home"]:::client
  H --> PR["Profile"]:::client
  PR --> LI["Limits"]:::client
  PR --> ML["Money Lock"]:::client
  H --> P["Pay, amount, review"]:::client
  LI --> LE["Change a limit"]:::client
  LE -->|"lower"| LD["Lowered, starts now"]:::host
  LE -->|"above bank maximum"| LX["Choose less"]:::err
  LE -->|"raise"| LS["Confirm it's you"]:::engine
  LS --> LW["Waiting period"]:::wait
  P --> C{"Checks"}:::engine
  C -->|"over limit"| E1["Over your limit"]:::wait
  C -->|"limit waiting"| E2["Higher limit not active"]:::wait
  C -->|"funds locked"| E3["Some money is locked"]:::wait
  C -->|"repeat"| D["Possible repeat"]:::engine
  D -->|"send again"| D2["Second confirm"]:::engine
  D -->|"don't send"| D3["Not sent"]:::wait
  C --> S{"Step-up or signing"}:::engine
  D2 --> S
  S -->|"not passed"| E4["Could not confirm"]:::wait
  S -->|"changed after approval"| E5["Payment changed"]:::err
  S -->|"held"| HD["On hold, we will call"]:::wait
  HD -->|"no answer by deadline"| HC["Cancelled"]:::wait
  S -->|"clear"| OK["Sending, arrived"]:::host
  ML --> M1["Lock an amount"]:::client --> M2["Locked"]:::host
  ML -->|"already on"| M3["Money Lock is on"]:::client
  M3 --> M4["Confirm it's you"]:::engine --> M5["Unlock waiting"]:::wait --> M6["Unlocked"]:::host
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef wait fill:#F1F3F2,stroke:#566D61,color:#16231F
  classDef err fill:#FFEBEE,stroke:#C62828,color:#16231F
```

## Screens and the issues behind them

Images are in [payments-m2-screens/](payments-m2-screens/): 37 phone screens at 390 by 844, and 9 views each at 1440 by 900 and 1440 by 1200. File names start with the screen number.

| # | Screen | The one job | Issue |
|---|---|---|---|
| 01 to 03 | Log in, Home, Profile | Reach Limits and Money Lock | M1 shell |
| 04 | Your limits | See each daily limit and what is used | #300 |
| 05 | Lower a limit | Type a lower limit; it starts at once | #300 |
| 06 | Limit lowered | See the new limit | #300 |
| 07 | Above the bank maximum | Choose a lower number; Save stays off | #300 |
| 08 | Confirm it's you to raise | Face ID before a higher limit | #300, #301 |
| 09 | Waiting period | See when the higher limit starts; keep the old one | #300 |
| 10 | Limits, change waiting | See the waiting change in the list | #300 |
| 11 | Over your limit | Change the amount | #300 |
| 12 | Higher limit not active | Pay less, or see the date | #300 |
| 12b | We could not send this yet | New phone: see when payments open again; Done | #302, #307 |
| 13 to 15 | Pay, Amount, Review | Same as M1 | M1 |
| 16 | Confirm it's you | Face ID with the server's reason | #301 |
| 17 | Approve this payment | Approve the amount and payee shown | #301 |
| 18 | Could not confirm | Start again; nothing was sent | #301 |
| 19 | Payment changed | Check the details; approve again | #301 |
| 20 | Possible repeat | Choose not to send, or send again | #303 |
| 21 | Send it again? | Second confirm | #303 |
| 22 | Not sent again | Done; nothing left the account | #303 |
| 23, 24 | Sending, Arrived | Same as M1 | M1 |
| 25 | Call-back hold | See when we will call; Done | #304 |
| 26, 27 | Home and Activity with a hold | Find it again; see when it is cancelled if we cannot reach you | #304 |
| 28 | Hold cancelled | Pay again; nothing was sent | #304 |
| 29 | Money Lock, off | Start locking | #306 |
| 30 | Choose an amount | Type the amount to lock | #306 |
| 31 | Locked | Done | #306 |
| 32 | Money Lock, on | See locked and available; unlock | #306 |
| 33 | Confirm it's you to unlock | Face ID before unlocking | #306, #301 |
| 34 | Unlock waiting | See when it unlocks (48 hours); keep it locked, no Face ID | #306 |
| 35 | Unlocked | Done | #306 |
| 36 | Some of your money is locked | Change the amount, or open Money Lock | #306 |

The call-back hold screens carry the plain "held for a call-back" status that #304 asks for. The operator release lives in M5 and is not designed here.

## Wording rules for refusals and holds

Every refusal and hold says first whether money moved, then gives one next action.

| Case | Title | Line under it | Action |
|---|---|---|---|
| Over limit | Over your PayNow limit | Nothing was sent. Your limit is S$2,000.00 a day. | Change amount |
| Higher limit waiting | Your higher limit is not active yet | Nothing was sent. It starts on 13 Dec. | Pay a smaller amount |
| Funds locked | Some of your money is locked | Nothing was sent. You can send up to S$1,000.00. | Change amount |
| Not confirmed | We could not confirm it's you | Nothing was sent. Start the payment again. | Try again |
| Changed after approval | The payment changed after you approved it | Nothing was sent. Check the details and approve again. | Check the details |
| Repeat declined | You chose not to send it again | Nothing left your account. | Done |
| New phone | We could not send this yet | Nothing was sent. Payments to this payee open again on 13 Dec, 8:42 am. | Done |
| Held | We will call you before sending this | We will call you by tomorrow 11:42 am. | Done |
| Hold cancelled | We could not reach you | Nothing was sent. Your money is available again. | Pay again |

Three rules keep the controls from leaking:

- A screen shows only figures the customer can already read in Limits or Money Lock: their own limit, what is used, the amount available. It never shows a bank threshold for step-up, signing, the repeat window, or scam scoring.
- The hold screen gives no reason and never says scam, fraud, risk or suspicious. It says we will call, from whom, and by when. It makes no claim about the payee or the payment. This avoids tipping off a customer or a payee who is part of a scheme.
- Nothing names a rule set, score, or code. Codes stay with Vy and never appear on a screen.

## Styleguide

Unchanged from the M1 prototype and the customer app (tokens in `:root`). No new colour, size, radius or shadow. M2 adds only small layout rules (page title, waiting line, signing card).

- **One hue, one meaning:** green for actions and "done". Grey for waits and "not now": over limit, waiting period, locked funds, hold, check not passed. Red only for "something must change": the payment changed after approval, and a limit above the bank maximum in the field.
- **No pill or chip badges.** "On hold" is plain caption text under the amount.
- **Elevation:** `--e1` rows, `--e2` cards, `--e3` primary button, `--e5` sheets.
- **Type:** Plus Jakarta Sans, line height 1.35 to 1.5, tabular figures for every amount.

### Component states

| Component | Default | Focus or selected | Disabled | Error | Loading | Empty |
|---|---|---|---|---|---|---|
| Limit row (gauge, used, waiting line) | White card, mint gauge | Pressed: mint | Not used | Not used | Not used | Not used |
| Limit amount field | White, green ring | Typing: caret | Save limit is off until valid | Red ring, "Choose S$5,000.00 or less." | Not used | "Enter the limit you want." |
| Step-up and signing sheet | Reason, Face ID button | Face ID overlay | Not used | Could not confirm | Face ID, then Done | Not used |
| Repeat warning | Two payment cards, safe action first | Pressed | Not used | Not used | Not used | Not used |
| Money Lock amount | White, green ring | Typing: caret | Lock is off until valid | Red ring, "You can lock up to S$1,000.00." | Not used | Not used |

## Notes for the build

- **Payee names, one rule.** A name that comes from a name check or a payment record is always shown masked as the server returns it, "Ben L***" (D-099: first word in full, every other word its first letter and "***"). This applies on Review, Sending, Arrived, hold, Home, Activity, duplicate cards and the second confirm. The only place the customer's own saved nickname ("Ben Lim") is shown in full is the Payees list and the Saved payees list on Pay, where the customer picks from names they typed. The app never receives or shows a bank-returned full holder name.
- **Step-up reason is generic.** Every step-up sheet says "Confirm it's you to continue." The server returns a reason code and the app maps every code to this one line, so no screen reveals why a check was asked.
- **Duplicate lookup scope.** The lookup runs on the token's tenant and customer, and the same debtor account. It never matches or shows another user's payment, including on a joint or business account. The response carries only the customer's own earlier order summary (payee masked name, amount, `createdAt`).
- **Call-back time.** Example: a hold made at 8:42 pm. The 4-hour call-back runs only inside 08:00 to 21:00, so 18 minutes count tonight and the remaining 3 h 42 min start at 08:00. `callBackBy` is tomorrow 11:42 am. `holdExpiresAt` is 24 hours from the hold, 13 Dec, 8:42 pm.
- The server decides step-up or signing, and the reason. The prototype's amounts (S$1,000.00, S$3,000.00) are examples.
- Waits are bank-profile values, all shown as the date and time the server returns, as instants. The app formats them in the tenant time zone (Singapore) as "13 Dec, 3:40 pm":
  - limit raise: 24 hours (screens 08 to 10, 12)
  - Money Lock unlock: 48 hours (screens 32 to 34). Keeping it locked needs no Face ID. Locking is instant.
  - new-device cooling-off (#302): 12 hours at least (screen 12b). The screen shows only when payments open again, never the SGD 200 total or the other limits; those show only in Settings. If a limit wait and the cooling-off both apply, show the one that opens last.
  - call-back: "We will call you by <time>" (`callBackBy`, 4 hours, inside 08:00 to 21:00 call hours; "tomorrow <time>" when not today. A hold at 8:42 pm gives tomorrow 11:42 am) on screen 25 and Home. Activity and the held row show "If we cannot reach you by <date, time>, we will cancel it" (`holdExpiresAt`, 24 hours).
- M1 screen 30, the new-payee cap, is a cap and not a wait. It is unchanged and the app never calls it cooling-off.
- Mask the phone number on the hold screen server-side. Never send the full number to the app.
- Screen 12b offers Done only. It never offers a smaller amount and gives no reason, so the screen does not show whether a lower amount would pass.

### Where each displayed value comes from

Every value is server-supplied. The BFF maps codes to copy and formats instants. It never computes, adds or subtracts any of them.

| Screen value | Source | Issue |
|---|---|---|
| `callBackBy`, `holdExpiresAt` (25, 26, 27) | ISO instants on the held order, computed from `scamHold.callBackHours` and `expiryHours` inside call hours (D-105). Order status needs a held-for-callback state, and a cancelled-on-expiry state with a reason code for screen 28 | #304 |
| Limit, used, bank maximum (04, 05, 07) | Limits read endpoint: `limit`, `used`, `bankMax`, pending raise `{amount, activeFrom}` | #300 |
| Limit `activeFrom` (09, 10, 12) | Pending raise `activeFrom`, computed by the server from `limits.raiseWaitHours` | #300 |
| `opensAt` and the refusal reason (11, 12, 12b, 36) | Problem Details extension: `reasonCode` plus `opensAt`. The server picks the latest when a limit wait and the cooling-off both apply (D-104). The BFF never merges them | #300, #302 |
| Step-up or signing, and the reason (16, 17) | Server decision and a reason code. Signing returns the signed amount and payee for display | #301 |
| Duplicate card (20, 21) | The case read (`GET /process/v1/payments/{id}`) stays `PENDING` and carries an optional `duplicate.earlier` with the customer's own earlier order summary (masked payee, amount, `createdAt`); there is no 409 and no `duplicateConfirmed` input on the order. The answer is a separate call, `POST /process/v1/payments/{id}/duplicate-answer` with `{"confirmed": true|false}` and an `Idempotency-Key`. A decline or no answer ends the case `REJECTED` with `DUPLICATE_DECLINED` or `DUPLICATE_NOT_CONFIRMED`. "4 minutes ago" is derived by the app from `createdAt` | #303 |
| `unlockAt` (32, 34) | Request time plus `moneyLock.unlockWaitHours`, stored by `payments`. The core lien stays until release. Needs request-unlock (step-up) and cancel-unlock (no step-up) endpoints | #306 |
| Available (32, 36) | `payments` computes balance minus liens (list-liens via `core-acl`). The BFF never subtracts. No stored balance (D-098) | #306 |
| Bank name, "Call from Harbour Bank" (25) | Tenant display name from configuration | #304 |
| Masked phone, "+65 •••• 0001" (25) | The customer's contact number from the `customer` service, masked there. The BFF reads the masked value from the customer contact endpoint | #304 |
| Account label, "Everyday ••• 0011" | The D-098 relationships read | #306 |
| Home banner "A payment is on hold" | The customer's list of held orders, or a filter on the existing order list | #304 |
| Time zone | Servers return instants. The app formats them in the tenant time zone (Singapore) | all |

- The M1 offline, server-error and unavailable screens apply here too and are not repeated.
- English only, as the customer app prototype. All copy fits with 30 percent more text.

## Design critique (seven-point rubric)

**Verdict:** ready for frontend build once Kiến and An review it.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Calm, blame-free. Grey for waits, so a hold does not read as a fault. |
| 2 | Focal hierarchy | PASS | One focal title or amount per screen, one primary button in the bottom third. |
| 3 | 60-30-10 | PASS | White and mint dominate; green only on actions; red on two cases. |
| 4 | Whitespace and density | PASS | One job per screen; every line under a title is 10 words or fewer. |
| 5 | Data | PASS | S$ with two decimals, tabular figures, masked names and numbers. |
| 6 | Cohesion | PASS | Same shell, bars, sheets and result layout as M1. |
| 7 | Micro-craft | PASS with notes | See open items. |

**How this was checked:** a Playwright script opened all 37 screens at 390 by 844 and 9 views at 1440 by 900 and 1440 by 1200 with 0 page errors. A second script clicked through from Log in: lower a limit, over-limit refusal, raise with Face ID, waiting-period refusal, Money Lock, locked-funds refusal, repeat warning and second confirm to Arrived, call-back hold, and unlock to the waiting screen. Each reached its expected screen. This is the designer's own critique, not an independent review.

**Open items**

- Bảo confirms the refusal and hold wording before the bank profile is frozen (Mai's note on #307).
- SMS-code step-up is the M1 customer app screen and is not repeated.
