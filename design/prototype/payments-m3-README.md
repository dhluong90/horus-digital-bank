# Bills, pay later and direct debits: M3 payment screens

A clickable prototype of the M3 customer screens in the Harbour Bank app. It follows on from [M1](payments-m1.html) and [M2](payments-m2.html) and uses the same shell, tokens and components. Design issue: #315. Build issue: #316. It covers:

- pay a biller, including the bank's own card or loan
- pay on a future date, and repeat a payment
- see, skip, change and cancel upcoming payments
- the day a scheduled payment runs: checks run again, and a refusal in neutral words
- set up a GIRO direct debit by approving an eDDA request; list, change and cancel direct debits

**Status:** first round, for the design critique and the review of Kiến and An. The customer app issue (#316) starts after the sign-off.

## How to open it

Open [payments-m3.html](payments-m3.html) in a browser. One file, no build step, loads only Google Fonts.

- On a desktop the app sits in a 390 by 844 phone frame. The left list groups the 41 screens by journey. The switch on the right sets what happens on the day a scheduled payment runs.
- On a phone (560px wide or less) the app fills the screen.
- Data is held in memory. **Start again from log in** resets it.

| To see | Do this |
|---|---|
| Pay a bill | Pay, Pay a bill, Sunrise Utilities, Continue, type 85, Review, Pay |
| Reference not found | Island Telco or Sunrise Utilities with a reference ending 00 |
| Pay your own card | Pay a bill, Harbour Platinum Card, Another amount, type 400 |
| Pay on a future date | On the amount screen tap the **When** row, On a date, pick Sun 20 Dec. It moves to Mon 21 Dec |
| Repeat | In the same screen tap **Repeat**, Every month |
| Skip, change, stop | Upcoming, Ben L***, then the three rows |
| The day it runs | Right panel: choose what happens, then **Move to Fri 18 Dec** |
| Approve a direct debit | Pay, Direct debits, Greatline Insurance, Approve, Face ID |
| Cancel a direct debit | Direct debits, one mandate, Cancel direct debit |

## The journey

Every screen is reached from Log in, through Home, the Pay tab or Profile. Payments use the M1 and M2 shell; the checks and holds of M2 apply to every payment made here.

```mermaid
flowchart LR
  L["Log in"]:::client --> H["Home"]:::client
  H --> P["Pay"]:::client
  H --> U["Upcoming"]:::client
  H --> G["Direct debits"]:::client
  P --> BL["Choose a biller"]:::client
  P --> PP["Pay someone"]:::client
  BL --> BR["Bill reference"]:::client
  BL --> BC["Your card or loan"]:::client
  BR -->|"not found"| BE["Check the reference"]:::err
  BR --> AM["Amount and date"]:::client
  BC --> AM
  PP --> AM
  AM -->|"today"| RV{"Review"}:::engine
  AM -->|"another day, repeat"| WH["Pick a date, repeat"]:::client
  WH --> RV
  RV -->|"today"| SE["Paid"]:::host
  RV -->|"later"| BK["Scheduled"]:::host
  BK --> U
  U --> UD["One payment or a plan"]:::client
  UD --> UA["Skip, change, stop, cancel"]:::engine
  UD -. "on the day" .-> CK{"Checks run again"}:::engine
  CK -->|"clear"| SS["Sent"]:::host
  CK -->|"limit, money"| NS["Not sent, nothing moved"]:::wait
  NS --> H
  G --> GR["Request to approve"]:::client
  GR --> GS["Confirm it's you"]:::engine --> GA["Approved"]:::host
  G --> GD["One direct debit"]:::client
  GD --> GC["Cancel with Face ID"]:::engine --> GX["Cancelled"]:::wait
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef wait fill:#F1F3F2,stroke:#566D61,color:#16231F
  classDef err fill:#FFEBEE,stroke:#C62828,color:#16231F
```

## Screens and the issues behind them

Images are in [payments-m3-screens/](payments-m3-screens/): 41 phone screens at 390 by 844 (`NN-name.png`), the same 41 at 1440 by 900 and 8 key views at 1440 by 1200 (`desktop-...`). File names start with the screen number.

API names are proposed. Kiến fixes the contract in #316 before the app is built; the existing routes are in `experience/payments-bff/api/openapi.yaml`.

| # | Screen | The one job | Issue | API it needs |
|---|---|---|---|---|
| 01 to 03 | Log in, Home, Pay | Reach bills, Upcoming, Direct debits | M1 shell | existing |
| 04 | Choose a biller | Find a biller, or your own card or loan | #310 | `GET /v1/payments/billers` (biller directory; own card and loan are listed as billers) |
| 05 | Bill reference | Type the reference; Continue stays off until the format fits | #310 | the biller's format rule from the directory |
| 06 | Reference not found | Check it on your bill | #310 | `POST /v1/payments/billers/{id}:validate-reference`, a check-digit refusal as Problem Details |
| 07 | Pay your card | Choose the statement balance, the minimum, or another amount; a loan shows its instalment | #310 | card or loan figures read through the ACL; a row shows only when the processor returns it |
| 08 | Amount and date | Type the amount; the When row shows today or the date | #310, #311 | `POST /v1/payments` with the biller creditor and `executeOn` |
| 09 | Review | Confirm who, how much, when | #310, #311 | same |
| 10 | Paid | Done | #310 | order read `GET /v1/payments/{id}` |
| 11 | Pick a date | Choose today or a day; a weekend or holiday says where it goes | #311 | `executeOn` as the server's effective date |
| 12 | Repeat | Choose how often and when it ends | #312 | recurring plan: frequency, `endsAfter` or `endsOn` |
| 13 | Review a scheduled payment | Schedule | #311, #312 | same as 09 |
| 14 | Scheduled | See the day it goes; open Upcoming | #311 | order read |
| 15 | Upcoming payments | See what is coming, in date order | #311, #312 | `GET /v1/payments/scheduled` |
| 16 | Repeating payment | See the next payments; skip, change, stop | #312 | `GET /v1/payments/recurring-plans/{id}` |
| 17 | Skip one | Confirm; the next date is shown | #312 | `POST /v1/payments/recurring-plans/{id}:skip` |
| 18 | Change the amount | New amount for payments still to come | #312 | `PATCH /v1/payments/recurring-plans/{id}` |
| 19, 20 | Stop all, Payments stopped | Confirm; nothing more is sent | #312 | `POST /v1/payments/recurring-plans/{id}:stop` |
| 21 | One scheduled payment | See it; cancel | #311 | order read |
| 22, 23 | Cancel one, Cancelled | Confirm; nothing was sent | #311 | `POST /v1/payments/scheduled/{id}:cancel`, audited |
| 24 | Nothing scheduled | Start a payment | #311 | empty list |
| 25 | Checking again today | See the checks run | #311 | order state and the status push (M4 #318) |
| 26, 27 | Not sent: limit, money | Say nothing moved; say what happens next | #311, #312 | refusal as Problem Details `reasonCode`; the plan continues |
| 28 | Sent | Done | #311 | order read |
| 29 | Home, payment not sent | Find the refusal again | #311 | the customer's order list |
| 30 | Your direct debits | See requests waiting (a request left open lapses) and active direct debits | #313, #314 | `GET /v1/payments/mandates`, `GET /v1/payments/mandate-requests` |
| 31 | Request to approve | Approve or decline; valid until you cancel | #313 | `POST /v1/payments/mandate-requests/{id}:approve` or `:decline` |
| 32 | Most each time | Set the most they can collect | #313, #314 | `limit` on approve; `POST /v1/payments/mandates/{id}:set-limit` |
| 33 | Confirm it's you | Face ID before approving | #313, #301 | step-up (existing `/v1/payments/step-ups`) |
| 34, 35 | Approved, Declined | Done | #313 | mandate read |
| 36 | One direct debit | See limit and recent debits; change or cancel | #314 | `GET /v1/payments/mandates/{id}` |
| 37, 38 | Cancel one, Cancelled | Face ID, then confirm; their next request is refused | #314 | `POST /v1/payments/mandates/{id}:cancel`, idempotent, audited |
| 39, 40 | Debit taken, Debit refused | Read the alert | #313, #314 | debit advice event and push |
| 41 | No direct debits | Wait for a request | #314 | empty list |

## Wording rules for refusals on the day (D-105)

A refusal says first whether money moved, then what happens next. It never mentions scam, fraud or risk, and it names no rule or score. The customer sees only figures they can already read themselves: their own limit, their own balance.

| Case | Title | Line under it | Action |
|---|---|---|---|
| Limit was lowered | We could not send your payment today | Nothing was sent. Your PayNow limit is S$200.00 a day. | Pay a smaller amount |
| Not enough money | We could not send your payment today | Nothing was sent. Everyday did not have enough money. | Pay it now |
| Debit after cancel | Debit refused | You cancelled this direct debit. Nothing was taken. | Done |

A repeating payment carries on after one refusal: the screen shows the next date, "Next payment Mon 18 Jan".

Other reasons (funds locked, new-phone wait, payee changed) reuse the M2 refusal wording. The optional channel hold before the due date (#311, off by default) reuses the M2 call-back screens and is not redrawn.

## Styleguide

Unchanged from M1 and M2: same tokens in `:root`, no new colour, size, radius or shadow. M3 adds only layout pieces built from them.

- **One hue, one meaning:** green for actions and "done". Grey for a refusal, a wait and a cancellation. Red only for a field the customer must fix (a reference not found).
- **No pill or chip badges.** Dates sit in a plain tile; "Next payment" and "Skipped" are caption text.
- **Elevation:** `--e1` rows, `--e2` cards, `--e3` primary button, `--e5` sheets.
- **Type:** Plus Jakarta Sans, line height 1.35 to 1.5, tabular figures for every amount and date.

### Component states

| Component | Default | Selected or focus | Disabled | Error | Loading | Empty |
|---|---|---|---|---|---|---|
| Biller reference field | White, grey ring | Typing: green ring | Continue is off until the format fits | Red ring, "We could not find this account." | Not used | Placeholder shows the format |
| Option row (when, repeat, ends, card amount) | White, grey ring | Green ring, ticked | Not used | Not used | Not used | Not used |
| Calendar day | Plain number | Green circle | Past days are faint | Not used | Not used | Not used |
| Upcoming row | Date tile, name, amount | Pressed: mint | Skipped: struck through | Not used | Not used | "Nothing scheduled" |
| Direct debit limit field | White, green ring | Typing: caret | Save is off until valid | Red ring, "Choose S$300.00 or less." | Not used | "Anything above this is refused." |

## Notes for the build

- **Names.** Any name from a payment record is masked as the server returns it ("Ben L***", D-099). Biller names are shown in full. The customer's own references and the last four digits of an account number may be shown to them.
- **Dates.** Every date comes from the server: the effective run date after the bank calendar (a weekend or a Singapore public holiday moves it to the next working day; a plan keeps its original date), the next run dates of a plan, and the last debit dates. The app never computes a business day, adds months or counts payments. It formats instants in the tenant time zone.
- **Checks on the day.** The "Checking again today" screen is the order state while the checks run; the app gets it by push with a fallback read (#318). A refusal on the day is a Problem Details answer with a `reasonCode`; the BFF maps the code to the wording above and never shows the code.
- **Plans.** One refusal does not end a plan. The refusal screen shows the next date from the plan read.
- **Direct debit limit.** The customer may set a limit at or below what the organisation asked, never above. Lowering needs no step-up; raising it again needs step-up.
- **Step-up.** Approving and cancelling a direct debit need step-up (#313, #314). Scheduling follows the M2 rule: the server decides step-up or signing when the order is created and the approval covers the schedule. It is not asked again on the day.
- The M1 offline, server-error and unavailable screens apply here too and are not repeated. English only, as the customer app prototype. All copy fits with 30 percent more text.

## Decisions from Mai

Product answers, logged as D-111 to D-117 in `docs/decisions.md`.

1. **Weekend or holiday:** the payment runs on the next working day. A repeating plan keeps its original date, so a Sunday run does not move later months.
2. **Direct debit limit:** capped at the organisation's request. Lowering it needs no step-up; raising it back toward the request does (screen 32 says so).
3. **Direct debits have no expiry.** They are valid until the customer cancels (screens 31, 34, 36). #313 drops the expiry.
4. **Unanswered request:** it lapses on the organisation's own date and the server returns it as expired. Screen 30 carries one line about it; no new screen.
5. **Card and loan figures:** the app shows a row only when the processor returns it. Card: statement balance, minimum due, due date. Loan: instalment and due date.

## Design critique (seven-point rubric)

**Verdict:** ready for frontend build once Kiến and An have reviewed it.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | A refused scheduled payment is grey, says nothing moved and what happens next. |
| 2 | Focal hierarchy | PASS | One title or amount per screen, one primary button in the bottom third. |
| 3 | 60-30-10 | PASS | White and mint dominate; green only on actions; red on one field error. |
| 4 | Whitespace and density | PASS | One job per screen; every line under a title is 10 words or fewer. |
| 5 | Data | PASS | S$ with two decimals, tabular figures, masked names. |
| 6 | Cohesion | PASS | Same shell, bars, sheets and result layout as M1 and M2. |
| 7 | Micro-craft | PASS with notes | Plan rows repeat the date in a tile and a title; acceptable for scanning. |

**How this was checked:** a Playwright script opened all 41 screens at 390 by 844, 1440 by 900 and 8 views at 1440 by 1200 with 0 page errors. A second script clicked through from Log in: pay a bill, a future date moved from a Sunday, a repeat, skip, change the amount, stop, cancel one, the day it runs with a refused limit, approve a direct debit and cancel it. Each reached its expected screen. This is the designer's own critique, not an independent review. Vietnamese and dark mode are not drawn (the prototype is English, light only).
