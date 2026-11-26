# Design directions: Harbour Bank digital banking MVP

This folder has three visual directions for the customer app of the HORUS Digital Bank layer, a white-label progressive web app for a licensed Singapore bank. "Harbour Bank" stands in for the real bank. Each direction shows the same five screens at 390 by 844: log in, home, PayNow entry, review with step-up, and receipt. **Status: superseded.** Direction B, Harbour Line, was the recommendation, but on 26 Nov 2026 the product owner's own two references replaced it (D-044). The approved prototypes are in [design/prototype](../prototype/). The directions are kept for the record.

| Direction | Interactive board | Overview image |
|---|---|---|
| A · Garden Passbook | [direction-a.html](direction-a.html) | [direction-a.png](direction-a.png) |
| B · Harbour Line | [direction-b.html](direction-b.html) | [direction-b.png](direction-b.png) |
| C · Evening Note | [direction-c.html](direction-c.html) | [direction-c.png](direction-c.png) |

Runner-up: A. The reasons are in [Recommendation](#recommendation).

## The journey all three directions design

```mermaid
flowchart LR
  L["1. Log in<br/>Face ID, passcode fallback"]:::client --> H["2. Home<br/>balances, actions, payment controls"]:::client
  H --> P["3. PayNow<br/>mobile number, amount, account"]:::client
  P -->|proxy lookup returns masked name| P
  P --> R["4. Review and confirm<br/>facts, then step-up"]:::client
  R -->|"new payee and S$1,000 or more"| S{"Face ID<br/>or SMS code"}:::engine
  S -->|"confirmed within 5 min"| OK["5. Receipt<br/>save payee, share, done"]:::host
  S -->|expired| R
  R -->|"under threshold, known payee"| OK
  OK -->|Done| H
  H -.-> T["Move money between own accounts"]:::client
  H -.-> B["Pay a bill, e.g. Sunrise Utilities"]:::client
  H -.-> C["Payment controls<br/>limits, block payments"]:::client
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
```

Each screen answers the four continuity questions in the same way across all three directions:

| Screen | Arrives from | Orientation | One job | Exit |
|---|---|---|---|---|
| 1 Log in | App launch or session timeout | Bank name and the customer's first name | Prove identity with Face ID | Home |
| 2 Home | Log in, Done on a receipt, Home tab | Home tab active | See money, start a payment | PayNow, Transfer, Bills, Payees, Payment controls |
| 3 PayNow | PayNow action or Pay tab | Back arrow and "PayNow" title | Enter mobile number and amount, see who it goes to | Review |
| 4 Review | Review button | Back arrow, the restated payment | Check the facts and approve with step-up | Receipt, or back to edit |
| 5 Receipt | Successful step-up | The sent amount and payee | Know it arrived | Save payee, Share, Done to Home |

Bill payment and own-account transfer reuse the PayNow pattern of each direction: the payee field becomes a biller (Sunrise Utilities, reference number) or a second own account, and step-up is not needed for own-account moves.

## Design brief

- **Who and when.** Mei Ling Tan, 34, lives in a Tampines HDB flat, works in an office in the CBD. She pays her sister back for a concert ticket on the evening MRT, phone in one hand, the other on a grab pole. She already uses two bank apps and PayNow every week. She distrusts anything that hides who the money goes to, because scam messages are a daily news topic.
- **Message.** "The money went to the right person, and only I could send it."
- **Feeling.** Calm certainty, low energy. Relief, not excitement.
- **Eye path.** Amount and payee name first, then the account it comes from, then the primary button in the bottom third.
- **Focus.** The amount, and on the PayNow screen the masked name returned by the proxy lookup.
- **Checking surface.** Masked payee name, mobile number, amount, source account. These are read line by line.
- **Soul.** A bank for people who move small sums often and want to see, every time, exactly who receives it.
- **Platform.** Mobile PWA shown in an iPhone frame (status bar, Dynamic Island, home indicator); the same layouts hold on Android with the system back gesture.
- **Images.** None needed. All pictures are inline SVG icons and drawn patterns; there are no photographs and nothing pretends to be one.
- **The default to beat.** White cards, a navy or red gradient header with the balance, a grid of eight round icon tiles, a bottom tab bar. None of the three directions uses that layout.

## Research board

Drawn from working knowledge of Singapore and its payment rules; no live web search was run for this round.

| Finding | Field | Carries |
|---|---|---|
| **MRT line diagrams**: every Singaporean reads a coloured line with stops, a terminus and a "you are here" mark | Culture, signage | B: progress as a line, no stepper |
| **Bank passbook**: line-by-line printed record updated at the ATM, still used by older customers | Culture, pre-digital task | A: accounts as ruled lines, receipt as a slip |
| **Guilloche engraving on SGD notes** (Portrait series security lines) | Imagery, craft | C: the engraved note object and the receipt seal |
| **Vanda Miss Joaquim**, the national orchid, purple and magenta | Colour, culture | C: orchid ramp |
| **"City in a Garden"**: green as the civic, everyday colour of the island | Colour, culture | A: mint and sage tints |
| **Red is luck in Chinese culture but error in UI**; most local banks already own red | Colour and perception | All three avoid red as an anchor; red stays for errors only |
| **MAS e-payment guidelines**: show the recipient's masked name before confirmation | Regulation, checking surface | The resolved name is the second hero on screen 3 in every direction |
| **Step-up for a new payee at S$1,000 or more, 5-minute expiry** (rule PAY-R-007) | Technology | The step-up copy, threshold and countdown on screen 4 |
| **Timetable boards** at bus interchanges: time on the left, destination on the right | Signage | B: home activity and receipt rows |
| **Wide grotesk signage type** of transit wayfinding | Art and craft | B: Archivo Expanded |
| **Face ID and haptics** as the customer's signature | Technology | Biometric first on log in and step-up; SMS code as the fallback |
| **Evening is when personal transfers happen** (splitting dinner, repaying family) | Culture, moment of use | C: dark key |

Category default: one bank red or navy, white cards, a hero balance band, an icon grid, promotional banners.

## Direction A · Garden Passbook

![Direction A](direction-a.png)

**Rationale.** Calm, plain relief. A payment reads as one sentence you could say out loud: send this much, to this person, from this account. Accounts sit on ruled lines like a passbook rather than in cards. The light ground with mint and sage tints suits Singapore: daylight use on the MRT, the "city in a garden" warmth, and a green that does not clash with red for luck or red for errors. Serif figures make amounts read like a written record rather than a dashboard.

| 60 · Neutral | 30 · Structure | 10 · Accent |
|---|---|---|
| Garden white `#F5F8F4`, white `#FFFFFF` surfaces | Mint `#E4F2EA`, sage `#CBE2D4`, ink `#10271F`, muted `#5A6D64` | Forest `#0F6E5C` (buttons, the verified tick, the seal); deep `#0B4F42` for accent text |

Type: **Newsreader** (serif; amounts and the payment sentence) with **Manrope** (labels, lists, buttons). Error colour `#B42318`, errors only.

- Idea: paying is saying a sentence. Vehicle: the passbook line and the spoken sentence.
- Composition: a sentence ("Send ... to ... from ...") on screen 3, restated on screen 4, and a slip on screen 5.
- Rule broken: no cards on home; accounts are ruled lines in one sheet.
- Delight: the receipt is a slip with a perforation and a garden seal stamped across it.

## Direction B · Harbour Line

![Direction B](direction-b.png)

**Rationale.** Confident and orderly, like a good MRT map. Every payment is a short trip drawn as a line: it starts at your account, stops at the payee and ends at "Arrived". Singaporeans read line diagrams every day, so progress needs no stepper and no explanation. Wide signage type, timetable rows and a deep harbour blue feel public, reliable and fast. The single marigold dot means "you are here" and nothing else, so the eye always finds the next step.

| 60 · Neutral | 30 · Structure | 10 · Accent |
|---|---|---|
| Paper `#F6F4EF`, white `#FFFFFF` surfaces | Harbour ink `#072536`, deep `#0A3D57`, pale `#EAF2F6`, muted `#53666F` | Harbour blue `#0B5E83` (line, buttons); marigold `#F2A900` with an ink ring only for "you are here" |

Type: **Archivo Expanded** (amounts, payee names, signage labels) with **Public Sans** (lists, buttons, body). Error colour `#B42318`, errors only.

- Idea: a payment is a trip you can watch. Vehicle: the MRT line diagram.
- Composition: a vertical line with stops on screens 1, 3, 4 and 5; quick actions on home are four stations on a horizontal line.
- Rule broken: no stepper, no progress bar; the line is the progress indicator.
- Delight: on the receipt the line runs into a terminus ring and the trip is listed like a timetable (8:43 pm left, 8:43 pm arrived).

## Direction C · Evening Note

![Direction C](direction-c.png)

**Rationale.** Quiet, private pride. The app is built around one object, a note engraved with fine guilloche lines like the security pattern on a Singapore dollar note. The note carries your balance at home, takes on the payee's name the moment PayNow finds them, and is sealed when the money lands. A deep orchid evening palette (the orchid is Singapore's national flower) with one champagne action colour feels discreet on the late MRT ride and in a dim room, where most personal transfers happen.

| 60 · Neutral | 30 · Structure | 10 · Accent |
|---|---|---|
| Night `#15101D`, surface `#1E1729`, raised `#2A2138` | Orchid note `#3B2A55` to `#2A1F3D`, text `#F4EFF8`, muted `#A79CB8`, verified tick `#C3A8E6` | Champagne `#E9C98D` with dark ink `#1C1408` (buttons, seal) |

Type: **Bricolage Grotesque** (amounts, names) with **Instrument Sans** (labels, lists, buttons). Error colour `#FF8A7A`, errors only, tuned for the dark ground.

- Idea: your money is one valuable object, and you can see it change hands. Vehicle: the engraved banknote.
- Composition: one central object that persists from log in to receipt, with the working zone beneath it.
- Rule broken: a dark key for a mass-market bank app.
- Delight: the receipt seal is drawn from the digits of the payment reference, so every receipt carries its own engraving.

## Recommendation

**Choose B, Harbour Line.**

1. **The idea is in the structure, not the paint.** The line is the progress indicator, the review route and the receipt. Change the logo and colour and it is still recognisably this product, which matters most for a white-label layer: each bank re-themes it by swapping one anchor colour (`#0B5E83`) and the line, buttons and stations follow.
2. **It speaks the customer's own visual language.** Every Singaporean reads MRT diagrams daily; "you are here" and "arrived" need no teaching.
3. **It is the strongest at the checking surface.** Payee name, number and amount sit on one route with clear weight, and the receipt's timetable rows give a dispute-ready record.
4. **It holds in daylight.** Light key, high contrast (lowest text contrast measured 5.3:1).

**Why not A first.** A is the calmest and closest to the light mint look of the HORUS cockpit, and it is a safe, good choice. But that closeness is the problem for a customer app: the bank's customers would get the same look as the bank's back-office tool, and a mint-and-forest theme is harder to hand to a bank whose brand is blue or red. Its home grid of four tinted tiles is also the part nearest the category default.

**Why not C.** C is the most memorable at a glance, but a dark-only key is a bet for a mass retail bank used at noon outdoors, and gold on plum leans "private banking" rather than everyday PayNow. It is the right choice only if the target bank wants a premium, younger positioning.

## Design critique (seven-point rubric)

How this was checked: the three boards and their fifteen single-screen renders (not kept in this repository) were opened at 390 by 844 and device scale 2, in each direction's one theme, English only. A script measured text contrast (WCAG ratio per text node), smallest text size, touch targets and horizontal overflow; text sitting on the gradient note in C was checked by hand against both ends of the gradient. The 1440 by 900 and 1440 by 1200 desktop checks were not run; this is a mobile-only set. Vietnamese fit was not tested because the brief is one language, English, for Singapore. This critique is by the designer of the work; it is not an independent review.

Measured results:

| Check | A | B | C |
|---|---|---|---|
| Text contrast failures | 0 of 78 (lowest 5.15:1) | 0 of 88 (lowest 5.3:1) | 0 of 91 (lowest 6.7:1); 22 on the note checked by hand, lowest 5.0:1 |
| Smallest text | 12px | 12px | 12px |
| Touch targets under 44 by 44 | 0 | 0 | 0 |
| Clipping or overflow | none | none | none |

Fixed during self-review: A's login seal overlapped the greeting and the receipt stamp covered the amount and mobile number (both moved); B's receipt split "+65 9123 4567" across two lines (moved to its own row); B's upcoming-stop ring was 2.1:1 against the ground (darkened to 3.7:1); C had a 40px-tall tappable strip behind the home note (made non-interactive; the gesture is a swipe); the step-up reason wrapped to a one-word line in A and B (shortened to "First payment to this payee, over S$1,000.").

### A · Garden Passbook

**Verdict:** Approved for product owner review. **Impression:** a calm, literate, trustworthy app that feels like a well-kept notebook.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Calm relief; the sentence makes the payment feel deliberate |
| 2 | Focal hierarchy | PASS | The amount wins on every screen; the resolved name is the second read on screen 3 |
| 3 | 60-30-10 | PASS | Forest only on buttons, tick and seal |
| 4 | Whitespace | PASS | Generous; the login has a large quiet middle |
| 5 | Data | PASS | Formatted S$ amounts, masked name, no raw codes |
| 6 | Cohesion | PASS | Same dock position, radius 16 and tap language on all five |
| 7 | Micro-craft | REVISE (low) | Home's four mint tiles are the nearest thing to a default; the serif italic "to / from" words are at their limit of legibility in sunlight |

### B · Harbour Line

**Verdict:** Approved for product owner review. **Impression:** orderly and quick, like a good transit map; the eye always knows the next stop.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Confident, public, reliable |
| 2 | Focal hierarchy | PASS | Amount in wide type is the heaviest mark; marigold points at the single current step |
| 3 | 60-30-10 | PASS with note | Marigold sits near the amber that status colours reserve for warnings. Here it has one meaning ("you are here"), always has an ink ring and a label, and never colours text |
| 4 | Whitespace | PASS | The PayNow screen has a gap above the button where the keyboard will sit |
| 5 | Data | PASS | Timetable rows align times and values |
| 6 | Cohesion | PASS | The line appears on four of five screens; radius 12 and button shape fixed |
| 7 | Micro-craft | REVISE (medium) | Wide type costs width: a long masked name such as "MUHAMMAD A***** B** A*****" must be tested at 390px and will need a wrap rule |

### C · Evening Note

**Verdict:** Approved for product owner review as the bold option. **Impression:** discreet and premium; the note object is the most memorable thing in the set.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS with note | Private pride fits evening use; may feel exclusive for a mass retail bank |
| 2 | Focal hierarchy | PASS | The note and its amount own every screen |
| 3 | 60-30-10 | PASS | Champagne only on actions and the seal; orchid limited to the note |
| 4 | Whitespace | PASS | The PayNow screen is the densest because it shows the keypad |
| 5 | Data | PASS | Text on the gradient note measured 5.0:1 or better |
| 6 | Cohesion | PASS | The note sits in the same place on all five screens |
| 7 | Micro-craft | REVISE (medium) | The guilloche reads a little like a contour map rather than an engraving; it needs a proper engraved rosette before a build. No light theme yet, so daylight legibility is untested |

## Open items before the build

- Design the other states for the chosen direction: proxy not found, name lookup timeout, limit exceeded, payments blocked, step-up expired, cooling-off after a new device, empty payees, loading, and a failed payment.
- Design the Bill Payment and own-account transfer screens, saved beneficiaries and the payment controls screen (limits and "block payments").
- Write the styleguide for the chosen direction: tokens, type scale, spacing, radius, elevation and component states, then hand it to frontend engineering.
- Test with text enlarged by 30 percent and with the longest real masked names.
- For white-label use, render the chosen direction in two other bank anchor colours to prove the theme swap.
