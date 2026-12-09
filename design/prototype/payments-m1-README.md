# Pay anyone: M1 payment screens

A clickable prototype of the M1 payment screens in the Harbour Bank customer app: pay by account number, by PayNow proxy and by QR, payees, and receiving with PayNow. The three ways to pay share one amount, review, step-up and result path, the same way they share one payment process. Vy builds the customer app screens (#297) from this prototype.

**Status:** design critique passed by the designer (below); waiting for review by Kiến and Vy.

## How to open it

Open [payments-m1.html](payments-m1.html) in a browser. It is one file with no build step and loads only Google Fonts.

- **On a desktop** the app sits in a 390 by 844 phone frame. The lists on both sides jump to any of the 36 screens. The switches on the right set what happens next: the next payment (arrives, the name changed, or the receiving bank refuses it), the next QR scan (shop, friend, unreadable, expired), and whether the mobile is already linked to PayNow at another bank.
- **On a phone** (560px wide or less) the app fills the screen and the lists are hidden.
- On a keypad screen you can also type digits and press Backspace.
- Data is held in memory only. **Start again from log in** resets it.

Demo customer Satish Kumar: Everyday S$5,000.00, Savings S$10,000.00. Saved payees: Ben Lim (PayNow mobile), Landlord (Merlion Bank account), Siti (PayNow mobile).

| To see | Do this |
|---|---|
| Name from your bank | Account number, Harbour Bank, any 12 digits |
| Name you enter (no name check) | Account number, any other bank |
| PayNow name check | Mobile +65 8765 4321, NRIC S1234567D or UEN 201912345K |
| Not registered with PayNow | Mobile +65 9000 0000, or any other NRIC |
| The name has changed | Set **Next payment** to "New name", then pay Ben Lim |
| Receiving bank did not accept it | Set **Next payment** to "Refused", then send any payment |
| QR with the amount set | **Next QR scan** "Shop", then tap the viewfinder |
| QR with any amount | **Next QR scan** "Friend" |
| QR cannot be read, QR expired | **Next QR scan** "Unreadable" or "Expired" |
| Step-up | Pay a new payee, or S$1,000.00 or more |
| Linked at another bank | **Linking PayNow** "At another bank", then link the mobile |

## The journey

Every screen is reached from Log in through Home, the Pay tab, the Payees tab or Profile. The three ways to pay meet at the same amount screen, so the customer learns one review, one step-up and one result.

```mermaid
flowchart LR
  L["Log in<br/>Face ID"]:::client --> H["Home"]:::client
  H --> P["Pay tab<br/>choose how to pay"]:::client
  H --> Q
  H --> RG
  P --> AC["Account number<br/>bank and account"]:::client
  P --> PN["PayNow<br/>mobile, NRIC/FIN or UEN"]:::client
  P --> Q["Scan a QR"]:::client
  P --> SP["Saved payee"]:::client
  AC -->|"Harbour Bank"| NB["Name from your bank"]:::engine
  AC -->|"other bank"| NT["Name you enter"]:::engine
  PN --> NC{"Name check"}:::engine
  NC -->|"found"| AM
  NC -->|"not found"| E1["Not registered"]:::err
  Q -->|"amount set"| QF["Shop QR"]:::engine
  Q -->|"any amount"| AM
  Q -->|"bad or expired"| E2["QR cannot be used"]:::err
  NB --> AM["Name and amount"]:::engine
  NT --> AM
  SP --> AM
  QF --> RV
  AM --> RV{"Review"}:::engine
  RV -->|"new payee or S$1,000 or more"| SU["Confirm it's you"]:::engine
  RV -->|"otherwise"| SE["Sending"]:::engine
  SU --> SE
  SE --> OK["Arrived<br/>save payee"]:::host
  SE --> E3["Name has changed"]:::err
  SE --> E4["Bank did not accept"]:::err
  E3 -->|"check again"| NC
  OK -->|"Done"| H
  PY["Payees tab"]:::client --> PD["Payee<br/>pay, rename, delete"]:::client
  PD --> AM
  RG["Profile<br/>receive with PayNow"]:::client --> RL["Link mobile or NRIC"]:::client
  RL --> RS["Confirm it's you"]:::engine
  RS --> RD["Linked"]:::host
  RS --> E5["Linked at another bank"]:::err
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef err fill:#FFEBEE,stroke:#C62828,color:#16231F
```

## Screens

Screen images are in [payments-m1-screens/](payments-m1-screens/): 36 phone screens at 390 by 844, and 8 views at 1440 by 900 and 1440 by 1200.

| # | Screen | Arrives from | The one job | Exits to |
|---|---|---|---|---|
| 01 | Log in | App start | Log in with Face ID | Home |
| 02 | Home | Log in, Done on any result | See money, start a payment | Pay tab, Scan, PayNow, Payees, Receive with PayNow |
| 03 | Choose how to pay | Pay tab, Home | Pick account, PayNow, QR or a saved payee | 04, 08, 12, 22 |
| 04 | Bank and account | 03 | Enter bank and account number | 05, 06 or 07 |
| 05 | Choose a bank | 04 | Pick the bank | 04 |
| 06 | Name from your bank | 04, Harbour Bank | Confirm the name the bank returns | 22, or back |
| 07 | Name you enter | 04, another bank | Type the name on the account | 22 |
| 08 | Mobile number | 03, Home | Enter a mobile or pick a saved payee | 10 |
| 09 | NRIC/FIN or UEN | 08 | Enter an NRIC/FIN or UEN | 10 |
| 10 | Checking the name | 08, 09 | Wait about a second | 22 or 11 |
| 11 | Not registered | 10 | Change the number | 08 |
| 12 | Scan | 03, Home | Point the camera at a QR | 13, 22, 15 or 16 |
| 13 | Shop QR, amount set | 12 | Check shop and amount | 23 |
| 14 | Personal QR, any amount | 12 | Enter the amount (same as 22) | 23 |
| 15, 16 | QR cannot be read, QR expired | 12 | Scan again | 12 |
| 17 | Payees | Payees tab | Open a payee | 19 |
| 18 | No payees yet | Payees tab, empty | Pay someone | 03 |
| 19 | Payee | 17 | Pay, rename or delete | 22, 20, 21 |
| 20 | Rename | 19 | Change the name only you see | 19 |
| 21 | Delete | 19 | Confirm delete | 17 |
| 22 | Name and amount | 06, 07, 10, 12, 19 | Enter the amount; the name stays in view | 23 |
| 23 | Review | 13, 22 | Send | 24 or 25 |
| 24 | Confirm it's you | 23 | Face ID or SMS code | 25 |
| 25 | Sending | 23, 24 | Wait; steps light up | 26, 28 or 29 |
| 26, 27 | Arrived, payee saved | 25 | Save the payee, then Done | Home |
| 28 | Name has changed | 25 | Check the name again | 10 |
| 29 | Bank did not accept | 25 | Check the details | 04 or 08 |
| 30 | Profile | Profile tab | Open Receive with PayNow | 31 or 35 |
| 31 | Link mobile or NRIC | 30, Home | Pick the proxy and the account | 32 |
| 32 | Confirm it's you | 31 | Face ID | 33 or 34 |
| 33 | Linked | 32 | Done | Profile |
| 34 | Linked at another bank | 32 | Link the NRIC instead | 31 |
| 35 | PayNow is on | 30, Home | See the link; remove it | 36 |
| 36 | Remove link | 35 | Confirm removal | 31 |

## Error wording

Each error says first what happened to the money. The codes are for Vy; they never appear on a screen.

| Case | Title | Line under it | Primary action | API result |
|---|---|---|---|---|
| Proxy not registered | Not registered with PayNow | Check the number, or ask them to register. | Change number | `PROXY_NOT_FOUND` |
| Name changed since the check | The name has changed | Nothing was sent. Check who you are paying. | Check the name again | `PROXY_LOOKUP_MISMATCH` |
| QR unreadable or not a payment QR | This QR cannot be read | It may be damaged or not for payments. | Scan again | `QR_*` (bad CRC, malformed, unknown proxy type) |
| QR expired | This QR has expired | Ask for a new QR, then scan again. | Scan again | `QR_*` expired |
| Hub reject | The receiving bank did not accept it | Nothing left your account. Reason row shows the hub's customer-readable reason. | Check the details | `422 HUB_REJECTED` or `RJCT`, `reasonMessage` |
| Proxy held at another bank | Linked at another bank | Remove it there first, then try again. | Link my NRIC instead | proxy registration "already registered" code (#295) |

## Styleguide

The prototype uses the approved customer app styleguide unchanged: the tokens in `:root` of [customer-pwa.html](customer-pwa.html), which `channels/customer-web/src/styles/tokens.css` already copies. No new colour, font size, radius or shadow is added.

- **Type:** Plus Jakarta Sans; hero 44, big amount 48, title 26, heading 17, body 16, small 14, caption 13; tabular figures for every amount; line height 1.35 to 1.5.
- **Spacing:** 4pt grid (4, 8, 12, 16, 20, 24, 32, 40).
- **Radius:** tile 14, card 20, hero card and viewfinder 24, sheet 28, buttons and segmented control fully round.
- **Elevation:** `--e1` rows and cards, `--e2` panels, `--e3` primary button and balance card, `--e4` toast, `--e5` bottom sheets.

### 60-30-10

| Share | What | Where in M1 |
|---|---|---|
| About 60 | Ground `#F6FAF7`, white surfaces, mint `#E4F3EA` | Page, cards, rows, keypad, segmented control track, viewfinder |
| About 30 | Ink `#0D2A1E` to `#566D61`, deep green balance card | Names, amounts, captions, step lines |
| About 10 | Forest green `#0F6B47` | Primary buttons, done steps, "Name from PayNow" mark, QR corners |
| Errors only | Red `#B42318`, soft `#FDECEA` | Error results, Delete payee and Remove link |

One hue, one meaning: green is the action and "checked"; red is only for errors and the two destructive confirmations. The PayNow row keeps the sky tile of the customer app. No pill or chip badges: "New payee" and "Not paid yet" are plain caption text.

Measured contrast (WCAG): green on ground 6.20:1; ink-3 hints on white 5.59:1 and on ground 5.31:1; segmented text 7.69:1 (off) and 10.30:1 (on); error on ground 6.24:1; white on the red button 6.57:1; red on its soft tile 5.75:1; QR corners on mint 5.70:1; field border on white 3.06:1.

### New components and their states

| Component | Default | Selected or focus | Disabled | Error | Loading |
|---|---|---|---|---|---|
| Segmented control (Mobile, NRIC/FIN, UEN) | Mint track, ink-2 text | White thumb, deep green bold text, `--e1` | Not used | Not used | Not used |
| Name check result | White card, initials tile, name, line | Green "Name from …" mark under it | Not used | Name you entered: grey mark and a hint | Spinner in the field, "Checking the name with PayNow" |
| Viewfinder | Light sky-to-mint card, green corners, moving line | Not used | Not used | Error result screen | Line stops, "Reading the QR…" |
| Amount set by the QR | White card, amount, lock and "Set by the QR" | Not used | Not editable by design | Not used | Not used |
| Payee actions (Pay, Rename, Delete) | Mint round tiles | Pressed: mint-2 | Not used | Delete tile in soft red | Not used |
| Destructive button | Red fill, white text | Focus ring 3px green | Not used | Not used | Not used |

Fields, keypad, step line, review, step-up sheet, sending and result screens reuse the customer app components and their states.

## Notes for the build

- The step-up rule shown is the customer app's: a first payment to a payee, or S$1,000.00 or more. Saved payees that were paid before skip it (#294).
- A merchant QR with the amount set does not offer "Save payee"; a person or account does.
- On the result screens the reference and times come from the order; the date is the server's.
- The Pay tab of the built app keeps its rows for Between my accounts and Pay a bill below the three ways to pay; this prototype leaves them out to stay on M1.
- English only, as in the customer app prototype. All copy fits with 30 percent more text, but Vietnamese is not part of this app.

## Design critique (seven-point rubric)

**Verdict:** approved for frontend build, after review by Kiến and Vy. **Impression:** calm and familiar; the name is always in view before the money moves, and every error says first that the money did not move.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Errors lead with the money ("Nothing left your account", "Money: Not moved") |
| 2 | Focal hierarchy | PASS | The name card, then the amount; one primary button in the bottom third of every screen |
| 3 | 60-30-10 | PASS | White and mint dominate; green only on actions and checks; red only on errors and two destructive confirmations |
| 4 | Whitespace and density | PASS | One job per screen; every line under a title is 10 words or fewer; no ids, codes or raw values |
| 5 | Data | PASS | Every amount S$ with two decimals and tabular figures; account numbers grouped 3-3-6 |
| 6 | Cohesion | PASS | Same welcome, status bar, tab bar, step line, sheets and result layout as the 45 customer app screens; the three ways to pay share one review and result |
| 7 | Micro-craft | PASS with notes | See open items |

**How this was checked.** A Playwright script jumped to all 36 screens at 390 by 844 and saved them, then opened 8 views at 1440 by 900 and 1440 by 1200; it found 0 page errors. A second script clicked through every journey from Log in and reached each expected end screen: same-bank account to Arrived and Payee saved, other-bank account to Bank did not accept, PayNow saved payee without step-up, name changed then checked again, NRIC not registered, UEN found, all four QR cases, rename and delete, link, remove, and linked at another bank followed by linking the NRIC. I opened and read every phone screen and the 1440 views. This critique is by the designer of the work, not an independent review.

**Open items**

- Another bank's account has no name check over FAST, so screen 07 shows the name the customer typed and says so. If the hub offers an account name enquiry later, screen 06 serves both cases.
- Longest real masked names and business names (UEN) wrap to two lines in the name card; tested with "BAYSIDE FLOWERS PTE. LTD." only.
- The SMS code path of the step-up reuses the customer app's SMS screen and is not repeated here.
- Status while the hub is still deciding ("we are checking") belongs to M4 and is not designed here.
