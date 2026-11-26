# Customer app prototype

A clickable prototype of the Harbour Bank customer app (PWA) in direction B, Harbour Line. It covers the six customer journeys of the MVP, with their error states, so the product owner can click through them before any build starts.

**Status:** for the product owner's review. The direction is still pending his pick (see [directions](../directions/README.md)); the prototype is built so that a switch to direction A is a token swap.

## How to open it

Open [customer-pwa.html](customer-pwa.html) in a browser. It is one file with no build step; it loads only Google Fonts.

- **On a desktop** the app sits in a 390 by 844 phone frame. The screen list on both sides jumps to any of the 45 screens. Below the list, **Look** switches between Harbour Line and Garden Passbook, and **Next PayNow** makes the next PayNow payment fail at the receiving bank.
- **On a phone** (560px wide or less) the app fills the screen and the lists are hidden.
- Taps work everywhere. On a desktop you can also type digits and Backspace on any keypad screen.
- Data is held in memory only. Reloading the page or tapping **Start again from log in** resets it.

### Ways to reach each error

| Error | How to trigger it |
|---|---|
| Not enough money | Transfer more than S$5,000.00 from Everyday |
| Over daily limit (transfer) | Swap to Savings and move more than S$5,000.00 |
| Over today's PayNow limit | Type an amount above what is left of S$2,000.00 (the Review button stays off) |
| Not registered with PayNow | Enter +65 9000 0000 |
| Money returned | Set **Next PayNow** to "Bank rejects it", then send any PayNow |
| Reference format | Add Island Telco and enter fewer than 2 letters and 8 digits |
| Reference not valid for this biller | Use a reference that starts with 0, such as 0123456789 for Bayfront Town Council |
| Step-up | Pay a new mobile number (for example +65 8765 4321), or send S$1,000.00 or more |
| Payments paused | Pause all payments in Payment controls, then start any payment |

## Journeys and screens

Demo customer Alice Tan; Everyday S$5,000.00 and Savings S$10,000.00. Her own daily limits: PayNow S$2,000.00, bills S$10,000.00, between her accounts S$5,000.00. Saved payee Ben Lim (+65 9123 4567, shown as BEN L**) and saved biller Sunrise Utilities (account 1234567890).

```mermaid
flowchart LR
  L["Log in<br/>Face ID or passcode"]:::client --> H["Home"]:::client
  H --> T["Between my accounts"]:::client
  H --> P["PayNow"]:::client
  H --> B["Pay a bill"]:::client
  H --> C["Payment controls"]:::client
  H --> A["Activity"]:::client
  T --> RV{"Review"}:::engine
  P --> RV
  B --> RV
  RV -->|"new payee or S$1,000 or more"| SU["Confirm it's you<br/>Face ID or SMS code"]:::engine
  RV -->|otherwise| SE["Sending"]:::engine
  SU --> SE
  SE --> RC["Receipt"]:::host
  SE --> ER["Not moved or returned"]:::err
  RC -->|Done| H
  ER -->|"Change and retry"| RV
  A --> D["Payment detail<br/>status timeline"]:::host
  C --> LL["Lower a limit"]:::client
  C --> PA["Pause all payments"]:::client
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef err fill:#FFEBEE,stroke:#C62828,color:#16231F
```

Every screen has a phone-size image in [screens/](screens/) (390 by 844 at 2x), taken while clicking through the journeys.

| Journey | Screens | Count |
|---|---|---|
| 1 Sign in and home | 01 Log in, 02 Face ID, 03 Passcode, 04 Home, 05 Pay tab | 5 |
| 2 Move between my accounts | 06 From and to, 07 Choose an account, 08 Amount, 09 Review, 10 Moving, 11 Receipt, 12 Not enough money, 13 Over daily limit | 8 |
| 3 PayNow | 14 Mobile number or payee, 15 Finding the name, 16 Name and amount, 17 Review, 18 Confirm it's you, 19 Face ID, 20 SMS code, 21 Sending, 22 Receipt, 23 Payee saved, 24 Not registered, 25 Money returned | 12 |
| 4 Pay a bill | 26 Your billers, 27 Add a biller, 28 Reference, 29 Reference format, 30 Amount, 31 Review, 32 Receipt, 33 Reference not valid | 8 |
| 5 Payees and payment controls | 34 Payees, 35 Payment controls, 36 Lower a limit, 37 Limit lowered, 38 Pause all payments, 39 Payments paused, 40 Paying while paused, 41 Resume with Face ID, 42 Profile | 9 |
| 6 Activity | 43 Activity, 44 Payment detail, 45 Returned payment | 3 |
| Total | | 45 |

Desktop views: [00-desktop-1440x900.png](screens/00-desktop-1440x900.png), [00-desktop-1440x1200.png](screens/00-desktop-1440x1200.png), and the same app in direction A, [00-desktop-theme-a.png](screens/00-desktop-theme-a.png).

## Direction and tokens

Direction B, Harbour Line: every payment is a short trip drawn as an MRT line. The line is the progress indicator on every form (done stops are filled, the marigold dot is "you are here", upcoming stops are dashed), the route on every review, the terminus on every receipt, and the status timeline on every payment detail. On an error the line ends in a red stop.

All colours, fonts, radii and shadows are CSS custom properties at the top of the file. Direction A uses the same names with other values under `[data-theme="a"]`.

| Token group | Direction B values | Use |
|---|---|---|
| 60 neutral | ground `#F6F4EF`, surface `#FFFFFF`, hairline `#E4E1D8` | page, fields, sheets |
| 30 structure | ink `#072536`, ink-2 `#38505E`, ink-3 `#53666F`, pale `#EAF2F6`, tint `#D5E6EE`, upcoming stop `#5E8496` | text, rules, step-up panel |
| 10 accent | harbour blue `#0B5E83`, deep `#0A3D57` | the line, primary buttons, done stops |
| You are here | marigold `#F2A900` with an ink ring | the current stop only |
| Error | `#B42318`, soft `#FBEDEB` | errors and rejections only |
| Type | Archivo Expanded (amounts, names, titles, signage labels), Public Sans (lists, buttons, body) | |
| Radius | control 12px, sheet 20px, phone 52px | |
| Spacing | 4pt grid: 4, 8, 12, 16, 20, 24, 32, 40 | |
| Elevation | five shadows, `--e1` to `--e5` | toast, Face ID card, sheets |

Measured contrast (WCAG ratio): ink-3 on ground 5.46:1, ink-3 on the step-up panel 5.30:1, white on harbour blue 7.14:1, error on ground 5.98:1, upcoming stop ring on ground 3.66:1. Direction A: ink-3 on ground 5.15:1, white on forest 6.17:1.

## Design critique (seven-point rubric)

**Verdict:** ready for the product owner's review.
**Impression:** orderly and calm; on every screen the eye lands on the amount or the payee, and the line shows the next step.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Calm certainty. Errors say what happened to the money first ("Nothing was moved", "Your money is back in Everyday") |
| 2 | Focal hierarchy | PASS | Amount is the heaviest mark on amount, review and receipt screens; the masked payee name is the second read; the primary button is always in the bottom third |
| 3 | 60-30-10 | PASS | Blue only on the line, primary buttons and done stops; marigold only on the current stop; red only on errors |
| 4 | Whitespace and density | PASS | One task per screen; subtitles are 10 words or fewer; no ids or raw values on any screen |
| 5 | Data | PASS | Every amount is formatted S$ with two decimals; timetable rows align times and values; references are grouped in fours |
| 6 | Cohesion | PASS | One top bar, one tab bar, one button set, one radius ladder and the same line device on all 45 screens; the direction A swap changes tokens only |
| 7 | Micro-craft | PASS with notes | See the open items below |

**How this was checked.** A Playwright script clicked through all six journeys at 390 by 844 (device scale 2) and saved every screen; every screen was then opened from the list and checked for elements running past the screen edge, clipped amounts, text under 12px and touch targets under 44 by 44. Result: 45 of 45 screens captured, 0 overflow, 0 clipped amounts, 0 small text, 0 small targets, 0 script errors. Desktop renders were inspected at 1440 by 900 and 1440 by 1200, and in direction A. A sample of the phone screens was inspected by eye. English only; Vietnamese fit is out of scope for a Singapore customer app. This critique is by the designer of the work, not an independent review.

**Fixed during review:** the daily-limit gauges looked like sliders (knobs removed, the row is the tap target); the step-up panel no longer dims the payment facts above it; long error titles wrapped to three lines (title size reduced); the pause sheet left one word on its own line (copy shortened); the add-biller list sat too close to the search field; a newly added biller wrongly asked for step-up under S$1,000 (bills step up only at S$1,000 or more).

**Open items before the build**

- Real masked names can be long ("MUHAMMAD A***** B** A*****"); the name wraps at spaces, but it should be tested with the partner bank's longest names.
- Text enlarged by 30 percent has not been tested.
- Loading and empty states are designed for name lookup, sending and the biller search only; empty payees and an empty activity list are still to do.
- Step-up expiry (no answer in five minutes) shows the countdown but has no expired screen yet.
- Share on the receipt is left out on purpose; it needs the platform share sheet.
