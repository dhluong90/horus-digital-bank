# Pay anyone: M1 payment screens

This is a clickable prototype of the M1 payment screens in the Harbour Bank customer app. It covers:

- paying by account number, by PayNow proxy and by QR
- payees
- receiving with PayNow

All three ways to pay go through the same amount, review, step-up and result screens, just as they share one payment process. Vy builds the customer app screens (#297) from this prototype.

**Status:** second round. The prototype now covers the review findings from Kiến and An and the extra states Vy asked for. Kiến and An need to review it again.

## How to open it

Open [payments-m1.html](payments-m1.html) in a browser. It is a single file with no build step, and it loads only Google Fonts.

- **On a desktop** the app sits in a 390 by 844 phone frame.
  - The list on the left groups the 48 screens by journey. Only the open group shows its screens.
  - The switches on the right set what happens next.
- **On a phone** (560px wide or less) the app fills the screen and the lists are hidden.
- On a keypad screen you can also type digits and press Backspace.
- Data is held in memory only. **Start again from log in** resets it.

The demo customer is Satish Kumar.

- Accounts: Everyday S$5,000.00 and Savings S$10,000.00.
- Saved payees: Ben Lim (PayNow mobile), Landlord (Merlion Bank account) and Siti (PayNow mobile).

| To see | Do this |
|---|---|
| Name from your bank | Account number, Harbour Bank, any 12 digits |
| Name you enter (no name check) | Account number, any other bank |
| PayNow name check | Mobile +65 8765 4321, NRIC S1234567D or UEN 201912345K |
| Not registered with PayNow | Mobile +65 9000 0000, or any other NRIC |
| Name check fails or is throttled | **Name check** "Fails" or "Too many", then check any proxy |
| The name no longer matches | **Next payment** "New name", then pay Ben Lim. With a shop QR it shows "The QR details changed". |
| Bank did not accept, name check timed out, over the new payee limit, hub down | **Next payment** "Refused", "Timed out", "Over cap" or "Hub down" ("Over cap" needs a new payee and more than S$5,000.00) |
| QR with the amount set, QR with any amount | **Next QR scan** "Shop" or "Friend", then tap the viewfinder |
| QR cannot be read, QR type not supported, camera off | **Next QR scan** "Unreadable", "Not supported" or "No camera" |
| Offline or server error | **Connection** "Offline" or "Server error", then check a name, pay, or rename a payee |
| Payees loading | Open the Payees tab; the skeleton shows for about 0.7 seconds |
| Step-up (example rule) | Pay a new payee, or pay S$1,000.00 or more. Link or remove PayNow. |
| Linked at another bank | **Linking PayNow** "At another bank", then link the mobile |

## The journey

Every screen is reached from Log in, through Home, the Pay tab, the Payees tab or Profile. The three ways to pay all arrive at the same amount screen, so the customer learns one review, one step-up and one result. Grey end states mean "try again later". Red end states mean something about the payee or the QR must change.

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
  NC -->|"timeout or too many"| N1["Try again later"]:::wait
  Q -->|"camera off"| QC["Camera is off<br/>choose a photo"]:::client
  QC --> Q
  Q -->|"amount set"| QF["Shop QR"]:::engine
  Q -->|"any amount"| AM
  Q -->|"bad or unsupported"| E2["QR cannot be used"]:::err
  NB --> AM["Name and amount"]:::engine
  NT --> AM
  SP --> AM
  QF --> RV
  AM --> RV{"Review"}:::engine
  RV -->|"server asks for step-up"| SU["Confirm it's you"]:::engine
  RV -->|"otherwise"| SE["Sending"]:::engine
  SU --> SE
  SE --> OK["Arrived<br/>save payee"]:::host
  SE --> E3["Name no longer matches<br/>or QR details changed"]:::err
  SE --> E4["Bank did not accept"]:::err
  SE --> N2["Check timed out, over cap,<br/>unavailable, offline, server"]:::wait
  E3 -->|"check again"| NC
  OK -->|"Done"| H
  PY["Payees tab<br/>loading"]:::client --> PD["Payee<br/>pay, rename, delete"]:::client
  PD --> AM
  RG["Profile<br/>receive with PayNow"]:::client --> RL["Link mobile or NRIC"]:::client
  RL --> RS["Confirm it's you"]:::engine
  RS --> RD["Linked"]:::host
  RS --> E5["Linked at another bank"]:::err
  RD --> RM["Remove link"]:::client
  RM --> RX["Confirm it's you"]:::engine
  RX --> RL
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef wait fill:#F1F3F2,stroke:#566D61,color:#16231F
  classDef err fill:#FFEBEE,stroke:#C62828,color:#16231F
```

## Who decides step-up

The server decides when step-up is needed, and why. The app never applies a rule of its own.

- The payment order and the stream return `PENDING_AUTH` with a `stepUpHint` (`NEW_PAYEE`, `NEW_DEVICE`). The step-up and cooling-off rule sets set both of these as configuration.
- The sheet shows the reason it is given, for example "First payment to a new payee."
- In the prototype, step-up appears for a new payee or for S$1,000.00 or more. **This rule is only an example.** The product owner confirms the real values in the rule sets (#301, #294).
- Linking PayNow and removing it always ask for step-up, because both change where money sent to the customer lands (#295).

## What the name check shows

- A proxy or QR lookup returns only the masked name (`payeeNameMasked`) and an opaque `lookupId`. It never returns account data.
- The app shows that masked name. The payment order carries the `lookupId` and nothing else from the lookup.
- If the name no longer matches when the order is sent, the app does not show the new name. It says the name no longer matches and asks the customer to check it again. The fresh check then shows its own masked name before anything moves.
- Name enquiry for accounts at other banks is deferred (#362). For M1, screen 07 keeps the name the customer types and says so.

## Screens and the calls behind them

Screen images are in [payments-m1-screens/](payments-m1-screens/):

- 48 phone screens at 390 by 844
- 8 views at 1440 by 900 and 1440 by 1200

The "Call" column names the operation in the Payment Order v2 contract (PR #358), the customer service or the BFF. The "Status" column says whether the call exists today, which M1 issue creates it, or which gap (G1 to G5, listed below) is still open.

| # | Screen | The one job | Call | Status |
|---|---|---|---|---|
| 01 | Log in | Log in with Face ID | customer-bff `createSession` | Exists |
| 02 | Home | See money, start a payment | customer-bff `getHome` | Exists |
| 03 | Choose how to pay | Pick account, PayNow, QR or a saved payee | payments-bff `GET /v1/payments/methods`; customer `listPartyPayees` | #191; BFF route G1 |
| 04 | Bank and account | Enter bank and account number | payments `listFastParticipants` | Exists in v2; BFF route G1 |
| 05 | Choose a bank | Pick the bank | payments `listFastParticipants` (`FAST_PARTICIPANT_NOT_FOUND`) | Exists in v2; BFF route G1 |
| 06 | Name from your bank | Confirm the name Harbour Bank holds | None yet | **Blocked, G2.** Until it is built, Harbour Bank accounts use screen 07. |
| 07 | Name you enter | Type the name on the account | Creditor name in `createPayment` | #291 |
| 08, 09 | Mobile number; NRIC/FIN or UEN | Enter the proxy | Client only | n/a |
| 10 | Checking the name | Wait about a second | payments `createProxyLookup` | #292; BFF route G1 |
| 11 | Not registered | Change the number | `createProxyLookup` returns `PROXY_NOT_FOUND` | #292 |
| 12 | Name check failed | Try again | Hub timeout or unavailable on lookup | **G3**, no code yet |
| 13 | Too many name checks | Wait, then try again | hub-acl `PROXY_LOOKUP_RATE_LIMITED`; BFF `RATE_LIMITED` | **G3**, payments v2 does not pass it on |
| 14 | Scan | Point the camera at a QR | Client only | n/a |
| 15, 16 | Shop QR; personal QR | Check shop and amount, or enter it | `createProxyLookup` with `qrPayload` (returns `qr` amount and reference) | #293 |
| 17 | QR cannot be read | Scan again | `QR_PAYLOAD_INVALID`. An expired QR also lands here until G4 adds a code. | #293; G4 |
| 18 | QR type not supported | Pay another way | `QR_PROXY_TYPE_UNSUPPORTED` | #293 |
| 19 | Camera is off | Choose a photo or type a number | Client only (camera permission) | n/a |
| 20 | Name and amount | Enter the amount; the name stays in view | Client only | n/a |
| 21 | Review | Send | `confirmProxyLookup`, then payments-bff `createPayment` | #291 to #293 |
| 22 | Confirm it's you | Face ID or SMS code | `PENDING_AUTH` with `stepUpHint` on the stream; verify call | Rule #301, #294; **verify call G5** |
| 23 | Sending | Wait; the steps light up | payments-bff `streamPaymentStatus` | Exists |
| 24 | Arrived | Done, or save the payee | payments-bff `getPayment` | Exists |
| 25 | Payee saved | Done | Payee add | #294; write API not yet in the customer contract |
| 26 | Name no longer matches | Check the name again | `PROXY_LOOKUP_MISMATCH` | #292 |
| 27 | Bank did not accept | Check the details with them | Order `FAILED`, `HUB_REJECTED` or `RJCT`. The reason goes to the audit trail, not the screen. | #291 |
| 28 | Name check timed out | Check the name again | `PROXY_LOOKUP_EXPIRED`, `NAME_CHECK_REQUIRED` | #292 |
| 29 | QR details changed | Scan again | `QR_AMOUNT_MISMATCH`, `QR_REFERENCE_MISMATCH` | #293 |
| 30 | Over the new payee limit | Lower the amount | `NEW_PAYEE_CAP_EXCEEDED` (cooling-off rule set, `coolingOffCap`) | Exists in rule set |
| 31 | Payments not available | Try again | `HUB_UNAVAILABLE`; BFF `SERVICE_UNAVAILABLE`, `CORE_UNAVAILABLE` | Exists |
| 32 | No internet connection | Try again | Client only (no network) | n/a |
| 33 | Something went wrong | Try again | Any other 5xx | n/a |
| 34 | Payees loading | Wait | customer `listPartyPayees` | Exists in service; BFF route G1 |
| 35, 36 | Payees; no payees yet | Open a payee, or pay someone | customer `listPartyPayees` | Exists in service; BFF route G1 |
| 37 | Payee | Pay, rename or delete | customer `getPayeeFacts` | Exists in service; BFF route G1 |
| 38 | Rename | Change the name only you see | Payee rename | #294; write API not yet in the customer contract |
| 39 | Rename not saved | Try again | Payee rename fails (offline or 5xx) | #294 |
| 40 | Delete | Confirm delete | Payee delete | #294; write API not yet in the customer contract |
| 41 | Profile | Open Receive with PayNow | Proxy registration list | #295, #346; BFF route G1 |
| 42 | Link mobile or NRIC | Pick the proxy and the account | Proxy register | #295, #346 |
| 43 | Confirm it's you | Face ID | Verify call | **G5** |
| 44 | Linked | Done | Proxy register succeeds | #295, #346 |
| 45 | Linked at another bank | Link the NRIC instead | `PROXY_ALREADY_REGISTERED` | #346 |
| 46 | PayNow is on | See the link; remove it | Proxy registration list | #295, #346 |
| 47 | Remove link | Confirm removal | Proxy remove (`PROXY_NOT_OWNED` shows screen 33) | #295, #346 |
| 48 | Confirm removal | Face ID before removal | Verify call | **G5** |

### Gaps with no issue yet

These are listed for Tiến to raise as issues. None of them is dropped from the design.

- **G1, payments-bff customer routes.** The BFF has only `createPayment`, `streamPaymentStatus` and `getPayment`. The app also needs routes for these, each with BFF error codes:
  - proxy lookup create and confirm
  - the FAST participant list
  - the payee list, facts and writes
  - proxy registration list, register and remove
- **G2, own-bank account name (screen 06).** No call returns the account holder's name for a Harbour Bank account. It needs a core-acl account read through payments and the BFF. Until then, screen 07 serves Harbour Bank too.
- **G3, lookup failure codes.** `createProxyLookup` has no code for a hub timeout or for the hub being unavailable. The hub-acl `PROXY_LOOKUP_RATE_LIMITED` is not passed through by payments v2.
- **G4, expired dynamic QR.** #293 says an expired QR is refused, but no code exists. Until #293 or #290 adds one, it shows as "This QR cannot be read".
- **G5, customer step-up challenge and verify.** No BFF or iam call starts or verifies a customer step-up. The rule set (#301) is M2, but M1 already needs step-up for #294 and #295.

## Error wording

Each error first says what happened to the money. The codes are for Vy; they never appear on a screen.

| Case | Title | Line under it | Primary action | Codes |
|---|---|---|---|---|
| Proxy not registered | Not registered with PayNow | Check the number, or ask them to register. | Change number | `PROXY_NOT_FOUND` |
| Name check failed | We could not check the name | Nothing was sent. Try again in a moment. | Try again | G3 |
| Too many checks | Too many name checks | Wait a few minutes, then try again. | Done | `PROXY_LOOKUP_RATE_LIMITED`, `RATE_LIMITED` |
| QR unreadable or expired | This QR cannot be read | It may be damaged or not for payments. | Scan again | `QR_PAYLOAD_INVALID` (G4) |
| QR type not supported | This QR type is not supported | Pay by PayNow or account number instead. | Pay another way | `QR_PROXY_TYPE_UNSUPPORTED` |
| Name no longer matches | The name no longer matches | Nothing was sent. Check who you are paying. | Check the name again | `PROXY_LOOKUP_MISMATCH` |
| Name check timed out | The name check timed out | Nothing was sent. Check the name again. | Check the name again | `PROXY_LOOKUP_EXPIRED`, `NAME_CHECK_REQUIRED` |
| QR changed | The QR details changed | Nothing was sent. Scan the QR again. | Scan again | `QR_AMOUNT_MISMATCH`, `QR_REFERENCE_MISMATCH` |
| Over the new payee cap | Over the new payee limit | New payees can receive up to S$5,000.00 on day one. | Change amount | `NEW_PAYEE_CAP_EXCEEDED` |
| Hub reject | The receiving bank did not accept it | Nothing left your account. Check the details with them. | Check the details | `HUB_REJECTED`, `RJCT` |
| Hub or core down | Payments are not available right now | Nothing was sent. Try again in a few minutes. | Try again | `HUB_UNAVAILABLE`, `SERVICE_UNAVAILABLE`, `CORE_UNAVAILABLE` |
| No network | No internet connection | Nothing was sent. Connect, then try again. | Try again | Client |
| Server error | Something went wrong on our side | Nothing was sent. Try again in a moment. | Try again | 5xx |
| Proxy held at another bank | Linked at another bank | Remove it there first, then try again. | Link my NRIC instead | `PROXY_ALREADY_REGISTERED` |

The rejected screen never repeats the hub's reason, so it does not reveal whether the account is closed. The reason is kept in the audit trail.

## Styleguide

The prototype uses the approved customer app styleguide unchanged: the tokens in `:root` of [customer-pwa.html](customer-pwa.html), which `channels/customer-web/src/styles/tokens.css` already copies. It adds no new colour, font size, radius or shadow.

- **Type:** Plus Jakarta Sans. Sizes: hero 44, big amount 48, title 26, heading 17, body 16, small 14, caption 13. Every amount uses tabular figures. Line height is 1.35 to 1.5.
- **Spacing:** 4pt grid (4, 8, 12, 16, 20, 24, 32, 40).
- **Radius:**
  - tile 14
  - card 20
  - hero card and viewfinder 24
  - sheet 28
  - buttons and the segmented control fully round
- **Elevation:**
  - `--e1` for rows and cards
  - `--e2` for panels
  - `--e3` for the primary button and the balance card
  - `--e4` for toasts
  - `--e5` for bottom sheets

### 60-30-10

| Share | What | Where in M1 |
|---|---|---|
| About 60 | Ground `#F6FAF7`, white surfaces, mint `#E4F3EA` | Page, cards, rows, keypad, segmented control track, viewfinder, skeleton rows |
| About 30 | Ink `#0D2A1E` to `#566D61`, the deep green balance card, the grey "try again later" mark | Names, amounts, captions, step lines, neutral end states |
| About 10 | Forest green `#0F6B47` | Primary buttons, done steps, "Name from PayNow" mark, QR corners |
| Errors only | Red `#B42318`, soft `#FDECEA` | Errors where something must change; Delete payee and Remove link |

One hue has one meaning:

- Green is the action and "checked".
- Red is only for an error the customer must fix (not registered, name no longer matches, bank did not accept, QR unusable or changed, linked elsewhere) and for the two destructive confirmations.
- Waits and outages are grey (failed check, too many checks, timed out, over cap, unavailable, offline, server error). These are not the customer's mistake.

There are no pill or chip badges. "New payee" and "Not paid yet" are plain caption text.

Measured contrast (WCAG):

| Pair | Ratio |
|---|---|
| Green on ground | 6.20:1 |
| ink-3 hints on white | 5.59:1 |
| ink-3 hints on ground | 5.31:1 |
| Segmented text, off | 7.69:1 |
| Segmented text, on | 10.30:1 |
| Error on ground | 6.24:1 |
| White on the red button | 6.57:1 |
| Red on its soft tile | 5.75:1 |
| QR corners on mint | 5.70:1 |
| Field border on white | 3.06:1 |

The grey end-state mark uses ink-2 on mint, at 7.2:1 or more.

### New components and their states

| Component | Default | Selected or focus | Disabled | Error | Loading | Empty |
|---|---|---|---|---|---|---|
| Segmented control (Mobile, NRIC/FIN, UEN) | Mint track, ink-2 text | White thumb, deep green bold text, `--e1` | Not used | Not used | Not used | Not used |
| Name check result | White card, initials tile, masked name, line | Green "Name from …" mark | Not used | Name you entered: grey mark and a hint | Spinner in the field, "Checking the name with PayNow" | Not used |
| Viewfinder | Light sky-to-mint card, green corners, moving line | Not used | Camera off card, photo and PayNow options | Error result screen | Line stops, "Reading the QR…" | Not used |
| Amount set by the QR | White card, amount, lock and "Set by the QR" | Not used | Not editable by design | QR details changed | Not used | Not used |
| Payee list | Rows with initials, name, line | Pressed: mint-2 | Not used | Offline or server screen | Skeleton rows | No payees yet |
| Payee actions (Pay, Rename, Delete) | Mint round tiles | Pressed: mint-2 | Not used | Rename not saved hint; Delete tile in soft red | Not used | Not used |
| Destructive button | Red fill, white text | Focus ring 3px green | Not used | Not used | Not used | Not used |

Fields, keypad, step line, review, step-up sheet, sending and result screens reuse the customer app components and their states.

## Notes for the build

- Step-up comes from the server's answer (see "Who decides step-up"). Do not hard-code the example rule.
- A merchant QR with the amount set does not offer "Save payee". A person or an account does.
- On the result screens, the reference and times come from the order, and the date is the server's.
- The Pay tab of the built app keeps its rows for Between my accounts and Pay a bill below the three ways to pay. This prototype leaves them out to stay on M1.
- The prototype is English only, as is the customer app prototype. All copy fits with 30 percent more text, but Vietnamese is not part of this app.

## Design critique (seven-point rubric, second round)

**Verdict:** ready for frontend build once Kiến and An review it again.

**Impression:** calm and familiar.

- The masked name is in view before any money moves.
- Every end state says first whether money moved.
- Red now means "something must change", and grey means "try again".

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Errors lead with the money. Outages are grey, so they read as "wait", not as the customer's fault. |
| 2 | Focal hierarchy | PASS | The name card comes first, then the amount. Every screen has one primary button in its bottom third. |
| 3 | 60-30-10 | PASS | White and mint dominate. Green appears only on actions and checks; red only on errors the customer must fix and on two destructive confirmations. |
| 4 | Whitespace and density | PASS | One job per screen. Every line under a title is 10 words or fewer. No ids, codes or raw values appear on screen. |
| 5 | Data | PASS | Every amount is in S$ with two decimals and tabular figures. Only masked names appear. The mismatch screen no longer shows a name. |
| 6 | Cohesion | PASS | Same welcome, status bar, tab bar, step line, sheets and result layout as the customer app. The removal step-up reuses the payment sheet. |
| 7 | Micro-craft | PASS with notes | The 48-screen list fits 900px because groups collapse. See open items. |

**How this was checked**

A Playwright script jumped to all 48 screens at 390 by 844 and saved them. It then opened 8 views at 1440 by 900 and 1440 by 1200. It found 0 page errors.

A second script clicked through from Log in and reached every expected end screen:

- same-bank account to Arrived
- other-bank account to Bank did not accept, with no reason shown
- name no longer matches, with no new name shown, then a fresh check
- name check failed, too many checks, and offline and server error at lookup
- check timed out, over the cap, hub down, and offline and server error at payment
- all five QR cases, and QR details changed
- payees loading, rename, delete, and rename while offline
- link, then removal, which went through step-up first and was still linked before Face ID
- linked at another bank

I opened every phone screen and the 1440 views. This critique is by the designer of the work, not an independent review.

**Open items**

- Screen 06 is blocked on G2. Building it waits for that issue.
- The longest real masked names and business names (UEN) wrap to two lines in the name card. Only "BAYSIDE FLOWERS PTE. LTD." was tested.
- The SMS code path of the step-up reuses the customer app's SMS screen and is not repeated here.
- The status while the hub is still deciding ("we are checking") belongs to M4 and is not designed here.
