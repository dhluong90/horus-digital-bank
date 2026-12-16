# Status, receipt and activity: M4 payment screens

A clickable prototype of the M4 customer screens in the Harbour Bank app. It follows on from [M1](payments-m1.html), [M2](payments-m2.html) and [M3](payments-m3.html) and uses the same shell, tokens and components. Design issue: #323. Build issue: #324. It covers:

- every status in plain words, including "we are checking" and "with the receiving bank"
- alerts, including money received and a payment that came back
- the receipt
- ask for it back (recall) and the status of the request
- activity read from the bank for one account at a time, with an account selector, loading, empty and error states

**Status:** first round, for the design critique and the review of Kiến and An. The customer app issue (#324) starts after the sign-off.

## How to open it

Open [payments-m4.html](payments-m4.html) in a browser. One file, no build step, loads only Google Fonts.

- On a desktop the app sits in a 390 by 844 phone frame. The left list groups the 33 screens by journey. The switch on the right sets the result of the next payment.
- On a phone (560px wide or less) the app fills the screen.
- Data is held in memory. **Start again from log in** resets it.

| To see | Do this |
|---|---|
| We are checking | Right panel: We are checking. Pay, Ben Lim, type 250, Review, Send |
| Bank pending, not sent, arrived | Same, with another choice on the right |
| Alerts | Home, bell |
| Receipt | Activity, Ben L*** S$250.00, See receipt |
| Ask for it back | Activity, Ben L*** S$250.00, Ask for it back, Send request, Face ID |
| A return | Activity, Siti R*** with the plus sign |
| Money received | Activity, Tan W*** J***, or the alert on Home |
| Activity from the bank | Activity tabs, **Show earlier**, Savings interest |
| Another account | Activity tabs, tap the account at the top, Savings |
| One account only | Screen list, Activity, one account (33) |

## The journey

Every screen is reached from Log in, through Home, the bell, or the Pay and Activity tabs.

```mermaid
flowchart LR
  L["Log in"]:::client --> H["Home"]:::client
  H --> P["Pay, amount, review"]:::client
  P --> C{"Result from the bank"}:::engine
  C -->|"arrived"| A1["Arrived"]:::host
  C -->|"no answer"| A2["We are checking"]:::wait
  C -->|"bank pending"| A3["With the receiving bank"]:::wait
  C -->|"refused"| A4["Not sent"]:::wait
  A2 -. "push" .-> A5["Alert: it arrived"]:::host
  H --> AL["Alerts"]:::client
  AL --> IN["Money received"]:::host
  AL --> RT["It came back"]:::wait
  H --> AC["Activity"]:::client
  AC --> D["One payment"]:::client
  AC --> CO["Entry from the bank"]:::client
  D --> RC["Receipt"]:::host
  D --> RA["Ask for it back"]:::client
  RA --> RS["Confirm it's you"]:::engine --> RQ["Request sent"]:::host
  RQ --> CS["Your request"]:::client
  CS -->|"bank agreed"| RT
  CS -->|"not agreed"| NR["Payment stays as paid"]:::wait
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef wait fill:#F1F3F2,stroke:#566D61,color:#16231F
```

## Screens and the issues behind them

Images are in [payments-m4-screens/](payments-m4-screens/): 33 phone screens at 390 by 844 (`NN-name.png`), the same 33 at 1440 by 900 and 11 key views at 1440 by 1200 (`desktop-...`). File names start with the screen number.

API names are proposed. Kiến fixes the contract in #324 before the app is built; the existing routes are in `experience/payments-bff/api/openapi.yaml`.

| # | Screen | The one job | Issue | API it needs |
|---|---|---|---|---|
| 01 to 03 | Log in, Home, Pay | Reach alerts, activity, pay | M1 shell | existing |
| 04 | Arrived | See it arrived; open the receipt | #318 | order read `GET /v1/payments/{id}` |
| 05 | We are checking | Know we have not heard back, and that we will tell them | #318 | push on `UNKNOWN`, fallback read |
| 06 | With the receiving bank | Know the bank has not confirmed yet | #318 | push on hub pending, fallback read |
| 07 | Not sent | Know nothing was sent; try again | #318 | push on a failed order |
| 08 to 10 | Payment: on its way, we are checking, bank pending | See where the payment is | #318 | order read and `GET /v1/payments/stream` |
| 11 | Alert: it arrived | Hear the answer without a refresh | #318 | `GET /v1/payments/stream` |
| 12 | Alerts | Read what changed | #318, #320, #321 | the customer's alert list |
| 13 | Payment: arrived | Open the receipt; ask for it back | #322, #319 | order read joined with the recall case |
| 14 | Receipt | Share it as a file | #322 | `GET /v1/payments/{id}/receipt` (a file) |
| 15 | Ask for it back | Choose why; send the request | #319 | `POST /v1/payments/{id}/recall` |
| 16 | Confirm it's you | Face ID before the request | #319, #301 | step-up (existing) |
| 17 | Request sent | See that it was sent; open the request | #319 | recall case read |
| 18 to 20 | Your request: open, bank agreed, not agreed | See the case status | #319 | `GET /v1/payments/{id}/recall`, a case on the Process Engine |
| 21 | Alert: it came back | Hear a return | #320 | push on `RETURNED` |
| 22 | Payment: came back | See the money is back and why | #320 | order read, reason code mapped to words |
| 23 | Alert: money received | Hear money arrived | #321 | `payment-hub.credit.received.v1` through `payments-bff` push |
| 24 | Money received | See who, when, how much | #321 | the credit entry read from the core |
| 25 | Activity | See recent entries of one account, 20 a page | #322 | `GET /v1/payments/activity?accountId=&cursor=` from the core, joined with orders |
| 26 | Activity, earlier | Load the next page, back 12 months | #322 | same cursor |
| 27 to 29 | Loading, no activity, could not load | Wait, start, or try again | #322 | same |
| 30 | Entry from the bank | Read an entry with no payment detail (interest, salary) | #322 | core entry only |
| 31 | Choose an account | Pick which account's activity to read | #322 | the customer's account list (existing) |
| 32 | Activity, Savings | See another account's entries, same paging | #322 | same, with that `accountId` |
| 33 | Activity, one account | See the list with no selector | #322 | same |

## Status wording

One table maps each order state to what the customer reads. Wording is a configurable table (#318); the app never shows a state name.

| Order state | Title | Line under it | Screen |
|---|---|---|---|
| Created, checked, approved, routed, sent | On its way | It should arrive in a few seconds. | 08 |
| No answer from the bank (unknown) | We are checking this payment | We will tell you as soon as we know. | 05, 09 |
| Hub pending | With the receiving bank | The bank has not confirmed yet. | 06, 10 |
| Settled | Arrived | S$250.00 reached Ben L***. | 04, 13 |
| Failed | We could not send this payment | Nothing was sent. Your money is available. | 07 |
| Returned | It came back | S$120.00 is back in Everyday. | 22 |
| Held for a call, cancelled on hold | M2 screens 25 to 28 | | M2 |

Return reasons are mapped from the hub's code to plain words: the account could not receive it, or you asked for it back. Recall wording follows D-105: no reason beyond the customer's own, and no mention of scam, fraud or risk.

| Case | Title | Line under it | Action |
|---|---|---|---|
| Request open | We are looking into it | Your request is open. | See the payment |
| Bank agreed | Their bank agreed | Your money is on its way back. | See the payment |
| Not agreed | It could not be recalled | Nothing was returned. | See the payment |

## Activity by account (D-118)

Activity shows one account at a time. There is no combined list in M4 (parked). The server call takes an `accountId`; `core-acl` reads one account per call (#349).

- **Default:** the customer's main account (Everyday). Opening Activity from the tab bar always starts there.
- **Selector:** one outlined row under the title: account name and mask, with "Main account" or the balance underneath. Tap it for a sheet with the customer's accounts, one radio row each. Picking one closes the sheet and reloads the list for that account; paging goes back to the first 20.
- **Keeps the rules:** 20 entries per page, **Show earlier** for the next page, 12 months back (D-116), for every account. "In progress" payments show only on the account they were paid from.
- **One account:** no selector and no sheet. The account name sits as plain grey text under the title (screen 33).
- **Loading, empty, error:** the selector stays, so the customer can switch account while one fails to load.
- **Home:** "Recent activity" shows the main account only.
- **Entry from the bank** (30) names the account it belongs to.

## Styleguide

Unchanged from M1 to M3: same tokens in `:root`, no new colour, size, radius or shadow. M4 adds only layout pieces built from them: a push banner, a receipt sheet, text tabs, a status header and the account selector (the M1 account row and radio option).

- **One hue, one meaning:** green for actions, "arrived" and money in. Grey for checking, pending, not sent, not agreed. Nothing is red: no M4 state asks the customer to fix a field.
- **No pill or chip badges.** "In progress" is plain caption text. The unread mark is a dot, not a badge.
- **Elevation:** `--e1` rows, `--e2` cards, `--e3` primary button, `--e4` push banner, `--e5` sheets.
- **Type:** Plus Jakarta Sans, line height 1.35 to 1.5, tabular figures for every amount.

### Component states

| Component | Default | Selected or focus | Disabled | Error | Loading | Empty |
|---|---|---|---|---|---|---|
| Activity row | Tile, name, line, amount | Pressed: mint | Not used | Not used | Grey skeleton rows | "No activity yet" |
| Account selector | White card, grey ring, name and line | Pressed: mint; sheet row has green ring, ticked | Not used | Not used | Same as Activity | Not used |
| Activity tabs | Grey text | Green text, green underline | Not used | Not used | Same | Same |
| Status header | Grey tile while waiting | Green tile when arrived | Not used | Grey tile, "Not sent" | Same as waiting | Not used |
| Reason row (recall) | White, grey ring | Green ring, ticked | Not used | Not used | Not used | Not used |
| Push banner | White card, tile, two lines | Not used | Not used | Not used | Not used | Not used |

## Notes for the build

- **Activity is read from the core** with cursor paging and joined to our orders where the reference matches (D-090). Entries the core has but we do not (interest, salary) show the core description only (screen 30). Entries still in progress come from our orders and show first under "In progress". Nothing is copied into a channel database.
- **Status by push, with a fallback read.** No polling loop in the app (#318).
- **Names** are masked as the server returns them ("Ben L***", D-099). A payer's name on an inbound credit is masked by the bank's rule (#321).
- **Times** are server instants, formatted in the Singapore time zone. "Today" and "Yesterday" are the app's labels on those instants.
- **Receipt** shows amount, payee, date, reference, status and fee, and is shared as a file (#322). Share opens the phone's own share sheet.
- **Recall** is allowed only on an arrived payment. The window is 30 days from settlement (profile value `recall.windowDays`) and only for Pay Anyone by account and PayNow proxy. The server decides; the app shows the button only when the read says so.
- The M1 offline, server-error and unavailable screens apply here too and are not repeated. English only, as the customer app prototype. All copy fits with 30 percent more text.

## Decisions from Mai

Product answers, logged as D-111 to D-118 in `docs/decisions.md`.

1. **Recall:** 30 days from settlement, a profile value (`recall.windowDays`, default 30). Only Pay Anyone by account and PayNow proxy sent by the customer can be recalled. Not bills, the customer's own card or loan, GIRO or eDDA debits, SGQR merchant payments, or unsettled scheduled orders. Older cases are a dispute, not a recall. The server decides; the app shows the button only when the read allows it.
2. **Recall reasons:** by mistake, wrong amount, something else. Anything that sounds like a scam goes to the scam channel and is not designed here.
3. **Payer's note on money received:** the detail screen only (24), cut at 35 characters, escaped plain text. Never in the push (23) or the alert list. The payer's name stays masked.
4. **Activity:** 20 entries per page; the customer can go back 12 months. Older entries stay on statements.
5. **No in and out filter** on Activity (#322 does not ask for it).
6. **Per account (D-118):** Activity is shown for one account, selected by `accountId`; no combined view in M4.

## Design critique (seven-point rubric)

**Verdict:** ready for frontend build once Kiến and An have reviewed it.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Waiting states are grey and say what we will do next. Nothing is red. |
| 2 | Focal hierarchy | PASS | One title or amount per screen, one primary button in the bottom third. |
| 3 | 60-30-10 | PASS | White and mint dominate; green only on actions and arrival. |
| 4 | Whitespace and density | PASS | One job per screen; every line under a title is 10 words or fewer. |
| 5 | Data | PASS | S$ with two decimals, tabular figures, masked names. |
| 6 | Cohesion | PASS | Same shell, bars, sheets and result layout as M1 to M3. |
| 7 | Micro-craft | PASS with notes | The bell icon is small at phone size; the unread dot is the only cue. |

**How this was checked:** a Playwright script opened all 33 screens at 390 by 844, 1440 by 900 and 11 views at 1440 by 1200 with 0 page errors. A second script clicked through from Log in: pay Ben Lim with "we are checking", Activity paging, open a payment, ask for it back with Face ID. Each reached its expected screen. A third script (D-118) opened Activity, changed to Savings, paged, went back to Home and Activity (main account again) and closed the sheet from the scrim. This is the designer's own critique, not an independent review. Vietnamese and dark mode are not drawn (the prototype is English, light only).
