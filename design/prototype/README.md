# Customer app prototype

A clickable prototype of the Harbour Bank customer app (PWA) restyled to the product owner's finance-app reference: white and light mint surfaces, a forest-green accent and pill buttons. It covers the six customer journeys of the MVP, with their error states, so the product owner can click through them before any build starts.

**Status:** for the product owner's review. This look replaces direction B, Harbour Line; the screens, journeys and behaviour are unchanged.

**Payments (M1):** the pay-anyone screens (account number, PayNow proxy, QR, payees and receiving with PayNow) are in [payments-m1.html](payments-m1.html); see [payments-m1-README.md](payments-m1-README.md).

**Payments (M3):** bills, pay later, recurring payments and direct debits are in [payments-m3.html](payments-m3.html); see [payments-m3-README.md](payments-m3-README.md).

**Payments (M4):** status, recall, returns, alerts, receipt and activity are in [payments-m4.html](payments-m4.html); see [payments-m4-README.md](payments-m4-README.md).

**Payments (M5):** back-office repair, trace and match are in [payments-m5.html](payments-m5.html); see [payments-m5-README.md](payments-m5-README.md).

**Payments (M6):** overseas payments with a firm FX quote are in [payments-m6.html](payments-m6.html); see [payments-m6-README.md](payments-m6-README.md).

## How to open it

Open [customer-pwa.html](customer-pwa.html) in a browser. It is one file with no build step; it loads only Google Fonts.

- **On a desktop** the app sits in a 390 by 844 phone frame. The screen list on both sides jumps to any of the 45 screens. Below the list, **Next PayNow** makes the next PayNow payment fail at the receiving bank.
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

Demo customer Satish Kumar; Everyday S$5,000.00 and Savings S$10,000.00. His own daily limits: PayNow S$2,000.00, bills S$10,000.00, between his accounts S$5,000.00. Saved payee Ben Lim (+65 9123 4567, shown as BEN L**) and saved biller Sunrise Utilities (account 1234567890).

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

Desktop views: [00-desktop-1440x900-home.png](screens/00-desktop-1440x900-home.png), [00-desktop-1440x900-activity.png](screens/00-desktop-1440x900-activity.png), [00-desktop-1440x900-receipt.png](screens/00-desktop-1440x900-receipt.png) and [00-desktop-1440x1200-home.png](screens/00-desktop-1440x1200-home.png). The phone images are 390 by 844 at device scale 1: 45 phone screens and 4 desktop views, 49 images in all.

## What changed in this restyle

- **Look:** white and light mint surfaces, one forest-green accent, pill buttons, a deep-green balance card, round mint quick-action tiles, rounded-square tiles for every list row, and a segmented filter on Activity (All, Money in, Money out).
- **Progress:** a clean green step indicator replaces the MRT line and the marigold dot. Done steps are solid green with a check, the current step is a green ring, upcoming steps are pale.
- **Tabs:** a five-tab bar of MVP destinations only: Home, Pay, Activity, Payees, Profile. Analytics, budgets, goals and investments are not in the MVP and are not shown.
- **Removed:** the Look switch and direction A. The **Next PayNow** switch stays.
- **Log in** is a welcome screen on a soft mint-to-sky wash with a green Face ID button.
- **Unchanged:** all 45 screens, the six journeys, every error state and the step-up rules.

## Tokens

All colours, fonts, radii and shadows are CSS custom properties in `:root` at the top of the file.

| Token group | Values | Use |
|---|---|---|
| 60 neutral | ground `#F6FAF7`, surface `#FFFFFF`, hairline `#E3ECE6`, mint `#E4F3EA`, mint-2 `#CDE8D9` | page, cards, fields, tiles, tracks |
| 30 structure | ink `#0D2A1E`, ink-2 `#355043`, ink-3 `#566D61`, control border `#7D9A8B`, deep green `#0A4A32` | text, rules, balance card |
| 10 accent | forest green `#0F6B47` to `#137A4F` | primary buttons, active tab, selected chip, balance card, money in, done steps |
| List tiles | sky `#E4F1F8` / `#1B6389`, sand `#FBF1DC` / `#8A5300` | PayNow and bill tiles only |
| Error | `#B42318`, soft `#FDECEA` | errors and rejections only |
| Type | Plus Jakarta Sans 400 to 800 (Google Fonts), tabular figures for amounts | all text |
| Radius | tile 14, card 20, balance card 24, sheet 28, pill 999 | |
| Spacing | 4pt grid: 4, 8, 12, 16, 20, 24, 32, 40 | |
| Elevation | five shadows, `--e1` to `--e5` | cards, balance card, toast, menus, sheets |

Measured contrast (WCAG ratio): ink-3 on ground 5.3:1, control border on white 3.06:1, white on forest green 6.6:1 or more, secondary text on the green card 5.2:1, error on ground 5.98:1.

## Design critique (seven-point rubric)

**Verdict:** ready for the product owner's review. **Impression:** fresh, light and calm; the eye lands on the balance card or the amount, and the green steps show what comes next.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Errors say what happened to the money first ("Nothing was moved", "Your money is back in Everyday") |
| 2 | Focal hierarchy | PASS | The balance card on Home and the amount on every form, review and receipt; the primary button is in the bottom third |
| 3 | 60-30-10 | PASS | White and mint about 60 percent, green and ink about 30, green accent, sky and sand tiles and red about 10. Red only on errors |
| 4 | Whitespace and density | PASS | One task per screen; subtitles of 10 words or fewer; no ids or raw values |
| 5 | Data | PASS | Every amount is S$ with two decimals and tabular figures |
| 6 | Cohesion | PASS | One status bar, one tab bar, one button set, one radius ladder and one tile style on all 45 screens, from the log-in welcome onward |
| 7 | Micro-craft | PASS with notes | See the open items below |

**How this was checked.** A Playwright script clicked through all six journeys at 390 by 844 and saved every screen. All 45 phone screens and the desktop views at 1440 by 900 and 1440 by 1200 were opened and read. The script found 0 script errors. English only. This critique is by the designer of the work, not an independent review.

**Open items before the build**

- Real masked names can be long; test with the partner bank's longest names.
- Text enlarged by 30 percent has not been tested.
- Empty payees, empty activity and step-up expiry (no answer in five minutes) are still to design.
- Share on the receipt is left out on purpose; it needs the platform share sheet.
- Green means both the accent and money in or approved; approved states always carry a check and a label, so colour is never the only signal.
