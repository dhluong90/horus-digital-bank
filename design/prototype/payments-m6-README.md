# Overseas payment screens: M6 overseas with FX

A clickable prototype of the customer screens for sending money overseas in the Harbour Bank app. It follows on from [M1](payments-m1.html) to [M4](payments-m4.html) and uses the same shell, tokens and components. Design issue: #337. App issue: the one after #333 to #336. It covers:

- choosing a country and how it travels (PayNow link or bank transfer)
- who gets it, with the fields that corridor needs
- the purpose, only where the corridor asks for it
- a firm quote with a countdown, fees and who pays them
- a refusal when the amount is over the corridor limit
- tracking over days, including "we are looking into it"

**Status:** first round, for the design critique and the review of Kiến and An. The app issue starts after the sign-off.

## How to open it

Open [payments-m6.html](payments-m6.html) in a browser. One file, no build step, loads only Google Fonts.

- On a desktop the app sits in a 390 by 844 phone frame. The left list groups the 25 screens by journey. The switch on the right sets the quote timer.
- On a phone (560 px wide or less) the app fills the screen.
- Add `?frozen` to the address to stop the countdown (used for screenshots).
- Data is held in memory. **Start again from log in** resets it.

| To see | Do this |
|---|---|
| PayNow India, arrived | Home, Overseas, India, Continue, Continue, type 500, Get my rate, Confirm and pay, Face ID |
| Over the India limit | Same, type 1200, Get my rate |
| SWIFT with fees | Overseas, United States, Continue, Family support, Continue, type 1000, Get my rate |
| A quote expiring | Right panel: 8 seconds. Then SWIFT as above and wait |
| A new rate | After it expires, **Get a new rate**. The rate moves and says so |
| Tracking | After a SWIFT payment, **Track this payment**, or Home, the in-progress row |

## The journey

Every screen is reached from Log in, through Home or the Pay tab.

```mermaid
flowchart LR
  L["Log in"]:::client --> H["Home"]:::client
  H --> P["Pay"]:::client
  H --> C["Where is it going?"]:::client
  P --> C
  C -->|"India"| R["How fast?"]:::client
  R -->|"PayNow"| W1["Who gets it, name check"]:::engine
  R -->|"Bank transfer"| W2
  C -->|"United States"| W2["Who gets it, bank details"]:::engine
  W2 --> PU["Purpose"]:::client
  W1 --> A1["Amount in S$"]:::client
  PU --> A2["Amount in US$"]:::client
  A1 -->|"over the limit"| OV["Over your India limit"]:::wait
  OV --> A1
  A1 --> Q["Quote and countdown"]:::engine
  A2 --> Q
  Q -->|"expired"| Q2["Get a new rate"]:::wait --> Q
  Q --> S["Confirm it's you"]:::engine
  S --> D1["Arrived"]:::host
  S --> D2["On its way"]:::wait
  D2 --> T["Tracking"]:::host
  T -->|"past the deadline"| LT["We are looking into it"]:::wait
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef wait fill:#F1F3F2,stroke:#566D61,color:#16231F
```

## Screens and the issues behind them

Images are in [payments-m6-screens/](payments-m6-screens/): 25 phone screens at 390 by 844 (`phone-390x844-NN-name.png`), the same 25 at 1440 by 900 and 7 key views at 1440 by 1200.

API names are proposed. Kiến fixes the contract in the app issue.

| # | Screen | The one job | Issue | API it needs |
|---|---|---|---|---|
| 01 to 03 | Log in, Home, Pay | Reach Overseas | M1 shell | existing |
| 04 | Where is it going? | Pick a country | #334, #335 | corridor list from the profile |
| 05 | How fast? (India) | Pick PayNow or bank transfer | #334, #335 | routes per corridor |
| 06 to 08 | Who gets it (India): name, waiting, not found | See the name before paying | #334 | foreign proxy lookup, masked name |
| 09 | Amount (India) | Say how much to send in S$ | #334 | corridor limit read |
| 10 | Over your India limit | Know the limit and what is left | #334 | refusal with the cap |
| 11 | Quote with countdown (India) | See rate, fee and the hold | #333 | `POST /hub/v1/fx-quotes` through `payment-hub-acl` |
| 12, 13 | Arrived, Payment | See it reached them | #334 | order read |
| 14 | Who gets it (bank transfer) | Enter the details for the corridor | #335 | fields per corridor from the profile |
| 15 | Purpose | Pick the closest | #335 | purpose codes per corridor |
| 16 | Amount (US$) | Say how much they receive | #335 | indicative rate |
| 17 | Getting the rate | Wait for a firm rate | #333 | quote call |
| 18 | Quote with fees | Compare who pays fees, then confirm | #333, #335 | fee options OUR, SHA, BEN |
| 19 | Quote expired | Get a new rate | #333 | new quote id |
| 20 | Confirm it's you | Face ID before it is sent | M1 step-up | step-up (existing) |
| 21 | On its way | See it left; track it | #335 | order read |
| 22 to 24 | Tracking: intermediary, credited, looking into it | See each step and the next | #336 | hub tracking updates mapped to words |
| 25 | Home, in progress | Find it again | #336 | order list |

## What the customer reads

| Moment | Title | Line under it |
|---|---|---|
| Choosing | Where is it going? | Pick a country. We show how it travels. |
| Name found | Rahul S*** | Name from the UPI directory |
| Name not found | We could not find this number on UPI. Check it. | |
| Quote held | We hold this rate for you | 0:48, a bar that shortens |
| Quote expired | This rate has expired | Rates move. Get a new one to continue. |
| New rate | New rate. It moved up by S$0.60. | Shown once, above the button |
| Over the limit | That is over your India limit | You can send up to S$1,000.00 a day to India. |
| PayNow arrived | Arrived | ₹31,860 reached Rahul S***. |
| SWIFT sent | It should arrive in 1 to 3 working days | We will tell you at each step. |
| Sent | Sent | Your bank has sent the payment. |
| With the intermediary | With another bank | The payment is with a bank on the way to the recipient. |
| Credited | Credited | Maria's bank has the money. |
| Past the deadline | We are looking into it | This is taking longer than usual. |

Tracking wording is a configurable table (#336); the clickable page still shows the first draft of the "Sent" and "With another bank" titles. The app never shows a hub status code or the word "repair".

## The quote

The quote is the heart of the flow, so it has one clear shape:

- **Top card (green):** "You pay" in S$, and below it what the person gets in their currency. These two numbers are the answer.
- **Hold:** one line and a bar. "We hold this rate for you" and a countdown from 1:00 for PayNow and 2:00 for bank transfer (D-133). When it reaches 0:00 the top card turns grey, the fee choices dim and the button becomes **Get a new rate**. Nothing is red: an expiry is normal, not a mistake.
- **Fees (bank transfer):** three plain choices, each with the total you pay on its right. Share the fees (default), I pay all the fees, They pay the fees. The names OUR, SHA and BEN are never shown.
- **Rows under it:** rate, amount, our fee, overseas bank fees, when it arrives. Money carries its currency everywhere (S$, US$, ₹).
- **A new rate says so.** If the rate moved, one line says by how much, so the customer is not surprised.

## Keeping the form short

- **Country first.** The country decides the route, the fields and whether a purpose is asked. India by PayNow asks for one number; the United States asks for four details.
- **One question per screen.** Who, purpose, amount, quote. No screen has more than four fields.
- **Bank code looks itself up.** Typing the SWIFT code shows the bank's name under it with a tick.
- **Purpose is one tap** from seven choices, with the likeliest at the top.
- **Saved payees** (not drawn) will skip the first screens on a repeat payment.

## Styleguide

Unchanged from M1 to M4: same tokens in `:root`, no new colour, size, radius or shadow. M6 adds only layout pieces built from them: a country row, the quote card with its hold bar, a fee choice and a purpose list.

- **One hue, one meaning:** green for actions, "arrived" and the quote card. Grey for waiting, expired, over the limit and "looking into it". Red only on a field the customer must fix (a number not found).
- **No pill or chip badges.** "In progress" is plain caption text. Dots and ticks mark state.
- **Elevation:** `--e1` rows, `--e2` cards, `--e3` the primary button and the quote card, `--e4` the toast, `--e5` sheets.
- **Type:** Plus Jakarta Sans, line height 1.35 to 1.5, tabular figures for every amount. English only.

### Component states

| Component | Default | Selected or focus | Disabled | Error | Loading | Empty |
|---|---|---|---|---|---|---|
| Country row | Tile, name, line | Pressed: mint | Not used | Not used | Not used | Not used |
| Number field | White, grey ring | Green ring | Grey, "Continue" off | Red ring, message | Spinner and "Checking the name" | Not used |
| Quote card | Green, two amounts | Not used | Not used | Not used | Grey with skeleton | Grey when expired |
| Hold bar | Green, shortens | Not used | Empty at 0:00 | Not used | Not used | Not used |
| Fee choice | White, grey ring | Green ring, ticked | Dimmed when expired | Not used | Not used | Not used |
| Purpose row | Text, empty ring | Ticked | Not used | Not used | Not used | Not used |
| Tracking step | Hollow ring | Green dot, halo | Not used | Not used | Not used | Hollow, "expected by" |

## Decisions

1. **Country, then route.** India offers two routes in a sheet; the other countries go straight to bank transfer. The customer never picks "SWIFT" or "PayNow cross-border"; the sheet says how fast and what limit applies.
2. **The cap is a refusal, not a warning.** Over the corridor limit the order does not go on. The screen shows the limit, what was sent today and what can be sent, and one button: change the amount (#334).
3. **The rate is firm and shown before confirm** (#333). The countdown is on the quote screen itself; the button is the only thing that changes at expiry.
4. **Fees are three plain choices** with the total beside each (#335).
5. **Tracking is three steps and one date.** Sent, with the intermediary, credited, and an "expected by" date on the step to come.
6. **Late is calm.** Past the deadline the screen says "We are looking into it" and "your money is safe". The case goes to repair behind the scenes (M5 shows it).
7. **Purpose is asked only where the corridor requires it.** India by PayNow does not; bank transfer does.

## Rulings applied (D-131 to D-138)

- Hold: 60 seconds for PayNow, 120 for bank transfer. Fee choices and an indicative amount come before the quote is requested.
- Over the cap: a plain link, "Send by bank transfer instead", under the refusal; it carries the amount into the bank transfer flow.
- "They pay the fees" says "about" on what the recipient gets.
- Rupee is quoted "S$1 = ₹63.72"; US dollar "1 US$ = S$1.3412" (D-138).
- Tracking stays at three steps, never a compliance step (D-137). Fee amounts are placeholders (D-134).

## Open questions for Mai

Ruled by Mai on 16 Dec 2026. Each answer is in [docs/decisions.md](../../docs/decisions.md).

1. **Purpose on PayNow India.** Not asked; a per-corridor setting (D-131).
2. **Over the limit, offer bank transfer?** Yes, as a plain link, with its own checks (D-132).
3. **Quote length.** 60 seconds for PayNow, 120 for bank transfer, by setting (D-133).
4. **Our fee.** Tenant configuration per corridor; the figures are placeholders. Fee levels are for Luong (D-134).
5. **"They pay the fees".** Stays, shown as an estimate (D-135).
6. **Other corridors.** The identifier per corridor is profile data (D-136).
7. **Tracking steps.** At most four, never a compliance step (D-137).
8. **Rate direction.** Set per currency pair in the profile (D-138).

Follow-up for the prototype: show "about" on the amount when the recipient pays the fees, and the bank-transfer link under the limit refusal.

## Notes for the build

- Amounts are minor units with a currency on every value. No floating point in the app; the prototype uses floats only to draw.
- The quote id is stored on the order. The app sends it with the confirm; the server refuses an expired one. The countdown in the app is a display; the server decides.
- Expiry timer starts when the quote arrives, not when the screen opens, and survives a rotate or a background.
- A refused expired confirm shows the expired screen, not an error.
- Fields and purposes per corridor are profile data (#335); the app renders them, it does not hard-code a country.
- Tracking comes by push with a fallback read, as in M4 (#318, #336). No polling loop in the app.
- Names are masked as the server returns them. English only, as the customer app prototype.
- The phone width was checked at 390 by 844. It fills the screen at 560 px or less.

## Design critique (seven-point rubric)

**Verdict:** ready for frontend build once Kiến and An have reviewed it.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | The quote is calm. Expiry and the limit are grey, not red. |
| 2 | Focal hierarchy | PASS | One green card with the two amounts; one primary button per screen. |
| 3 | 60-30-10 | PASS | White and mint dominate; green on the quote card, actions and arrival. |
| 4 | Whitespace and density | PASS | The quote screen scrolls for the fee rows; the amounts and button stay in view. |
| 5 | Data | PASS | Currency on every amount, tabular figures, masked names. |
| 6 | Cohesion | PASS | Same shell, bars, sheets, steps and outcome layout as M1 to M4. |
| 7 | Micro-craft | PASS with notes | Fee choice text wraps to three lines at 390 px width; it still fits at 30 percent more text. |

**How this was checked:** a Playwright script opened all 25 screens at 390 by 844, 1440 by 900 and 7 views at 1440 by 1200 with 0 page errors. A second script clicked through from Log in: PayNow India over the limit, change the amount, quote, Face ID, arrived; then the United States with purpose, the 8-second timer, expiry, a new rate (S$1,353.20 became S$1,353.80), a different fee choice, Face ID and tracking. Each reached its expected screen. The designer then read the contact sheets of all 25 phone screens and the 1440 by 900 quote and country screens. This is the designer's own critique, not an independent review. Vietnamese and dark mode are not drawn (English, light only).
