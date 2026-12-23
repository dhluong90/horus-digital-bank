# Harbour look for the payment journey (issue #57)

Scope: amount, review, sending, receipt and Pay in `channels/customer-web`, plus the screens the journey passes through on the way (accounts, confirm it's you, refusals). Behaviour, routes and data flow do not change. No new colours.

Reference screens: Home, sign-in and the over-limit screen (`src/styles/app.css`, "Harbour hours" blocks; `src/styles/harbour.css`).

## Decisions in one place

1. One frame for every screen in the journey: a short painted scene on top, a cream sheet rising over it, the primary action pinned in a dock below. Home is the only screen with a figure on the sky.
2. Figures (amount, balances, references) sit on the cream sheet, never on the sky. Text on the sky is limited to the screen title. That keeps contrast certain on all four skies (morning, day, dusk, night) and keeps the sun clear.
3. Pay stops being a stack of bordered cards. It becomes grouped rows on the sheet, like "Your accounts" on Home.
4. The refusal screens already use the scene, but they carry two boxed, tinted text elements (the "Nothing was sent" pill and the refill note). Those go, as the product owner's rule says. They are part of this journey, so they are fixed here.
5. Mint stepper (`.route`) and mint tinted fact box (`.facts`) leave the money screens. Plain rows and hairlines replace them.

## 1. Styleguide and colour spec (Design Gate 1)

### Tokens to use (all exist in `tokens.css` and `harbour.css`)

| Role | Token | Use here |
|---|---|---|
| Sheet surface | `--c-paper` | sheet, dock background, tab bar |
| Row hairline | `--c-line` | dividers between rows (not `--c-hair`, which is the older cool grey) |
| Icon arch | `--c-arch`, `--c-arch-line` | icon holders on Pay and account rows |
| Neutral tag surface | `--c-tag` | skeleton rows, quiet icon holders |
| Text | `--c-ink` (15.1:1), `--c-ink-2` (8.7:1), `--c-ink-3` (5.5:1) on paper | title and figures, body, labels |
| Accent, the 10 | `--c-accent` (6.4:1 on paper, 6.5:1 under white text) | primary button, focus ring, the success mark, links |
| Limit and held back | `--c-amber` (6.5:1) | one dot and one dashed outline on the over-limit gauge only |
| Error | `--c-error` (6.5:1) | failed-to-send line only. A refusal is not an error: it uses ink and amber, not coral |
| Sky text | `--on-sky`, `--on-sky-2` | the screen title and back button on the scene. Already checked at 5.9:1 or better on every sky |
| Scrim, shadow | `--e3` primary button, `--e5` sheet lift | nothing else |

Not used on these screens: `--c-mint`, `--c-mint-2` as a text-box fill, `--c-sky`, `--c-sand`, `--c-amber-tint`, `--c-note`, `--c-error-soft`, `.chip`, `.kick`, `.facts`, `.banner` box styles. Sky and sand icon tiles carried no meaning, so they go: one hue, one meaning.

### 60-30-10 on these screens

- 60, neutral: cream sheet and dock (`--c-paper`), hairlines. This is about 60% of every screen, including the scene's own pale sky and water.
- 30, structure: the painted scene (muted greens, terracotta roofs, warm sky), ink text, the keypad numerals.
- 10, accent: forest green on the one primary button, the focus ring, the receipt's success mark, text links. One accent action per screen. Amber appears only when a limit holds a payment back. Coral appears only when a send fails.

### Type hierarchy (Plus Jakarta Sans, line-height at least 1.4 for text)

| Level | Size / weight | Where |
|---|---|---|
| Figure | 48 / 800, tabular, tracking -0.02em | amount entry, review amount, receipt amount. Scales down to 40 when the figure passes 9 characters; never truncates |
| Screen title | 27 / 800 on refusals, 17 / 700 on the scene bar | refusal heading; "Between my accounts", "Review", "Pay" on the sky |
| Section | 17 / 700 | "Manage" on Pay |
| Row title, value | 16 / 700, 15 / 600 | account, payee, method; receipt values |
| Body | 15.5 / 400, ink-2 | refusal sentence, one per screen |
| Label | 13 / 600, ink-3 | From, To, Time, hints |

Subtitles are 10 words or fewer. One language per screen: no English-plus-Vietnamese pairs. Every label may grow by 30% (Vietnamese): rows wrap, nothing is cut with an ellipsis except long account names in a one-line list row.

### Spacing, radius, elevation

- 4 pt rhythm: `--s-*`. Sheet padding 20 left and right, 24 top. Rows 56 to 68 high, 12 to 14 gap between icon and text. Dock: 12 above, 24 (safe area aware) below.
- Concentric radius: sheet top corners `--r-sheet` (28). Inside the sheet there are no cards. The amount field, when focused, is `--r-card` (20). Icon holders are the Home arch (62x60 on quick actions, 40x40 `ic-arch` in rows). Buttons are pills (`--r-round`) except the refusal button, which keeps its 18 radius from the over-limit screen. Pick one in the build: use the pill on all five screens, and move the refusal to the pill too.
- Elevation: sheet `--e5` (L5, lifts over the scene), primary button `--e3`, everything else flat. No shadows on rows.

### Scene and sheet frame (shared by all screens below)

- `<HarbourScene>` absolutely positioned at the top of the screen, full width, `aria-hidden`.
- Scene height at 390x844: Pay, accounts, amount, review 168; receipt 200; refusal 250 (as now); sending 260. On a short phone (height under 700) use `clamp(120px, 20svh, 200px)`.
- Scene bar over the sky: back button (44 round, `rgba(255,253,248,.88)`, as `.back` today) at left, title in `--on-sky` beside it. On Pay, the root tab, there is no back button and the title is 24 / 800.
- Sheet overlaps the scene by 28 px so a strip of river shows above its corner, as on Home.
- Crops of the one painting, to keep the family but vary the view: Pay, accounts, amount, review, receipt use viewBox `140 150 250 160` (shophouses and sun, as the refusal does now); sending uses `0 150 390 210` so the bumboat is in view; Home keeps its own.
- Time of day: the `t-morning`, `t-day`, `t-dusk`, `t-night` class on the stage already reaches every screen. Do not add per-screen sky colours.
- Laptop: the screen stays the phone-width column on the full-viewport harbour backdrop, as now. The 1440 view is that frame, centred; no wider layout.

## 2. One journey from Login (Design Gate 2)

Persistent context: signed-in customer, account names with masked numbers, the tab bar on the root tabs only. Inside the transfer the tab bar is hidden and the scene bar's back button is the way out, one step at a time. The exit from every path is Home, with balances refreshed.

```mermaid
flowchart TD
  A[Sign in<br/>scene + sheet, existing] --> B[Home<br/>balance on the sky, quick actions]
  B -->|Transfer quick action| D
  B -->|Pay tab| C[Pay<br/>grouped rows]
  C -->|Between my accounts| D[Accounts<br/>from and to]
  D --> E[Amount<br/>keypad]
  E --> F[Review<br/>one primary action]
  F -->|"bank asks for a check<br/>(other payment types)"| G[Confirm it's you / Approve<br/>Face ID or code]
  G --> H
  F -->|Move| H[Sending<br/>checked, sent, arrived]
  H -->|completed| I[Receipt<br/>amount, rows, Done]
  H -->|refused| J[Refusal<br/>nothing was sent]
  J -->|Change amount| E
  J -->|Send the amount that is left| H
  J -->|Open Money Lock| K[Money Lock]
  J -->|Back to home| B
  K --> B
  I -->|Done| B
  G -->|could not confirm| G
```

How the user arrives and leaves each screen is in section 3. The step-up screen is not named in #57's scope list but it sits inside the journey; it takes the same frame (light touch) so the customer does not fall back to mint mid-payment. If Un wants it out of #57, it needs its own issue before the demo.

## 3. Per-screen spec

Common to all: 390x844 is the reference phone; 1440x900 shows the same phone column at 430 max width, 836 high, centred on the backdrop. Primary action in the dock, always above the fold. Content scrolls; the dock does not.

### 3.1 Pay (root tab)

- Arrives from the tab bar. Exits to a payment flow, or to another tab.
- Phone: scene 168 with the title "Pay" on the sky (24 / 800), no back button. Sheet: no cards. Rows as on Home "Your accounts": 40x40 arch icon holder (`--c-arch`, icon in `--c-accent`), title 16 / 700, one line of 14 ink-3, chevron in ink-3, hairline `--c-line` between rows, row height 68. The group heading "Manage" (17 / 700) stays above Upcoming payments. Order is the bank's order, as now.
- Remove: the white bordered cards with shadow, the sky and sand tinted icon tiles, any "Coming soon" tag.
- Unavailable method: the row is plain muted text (ink-3 title, "Not available at your bank"), no chevron, not focusable, no tag.
- Loading: three skeleton rows (arch holder and two bars in `--c-tag`), `role="status"` with the visually hidden "Loading". No text "Loading" on screen.
- Empty: cannot happen (Payees, Receive, Bills, Upcoming are always listed). If the list fails to load, show every method; no error banner (existing rule).
- 1440x900: the same column; nothing stretches.

### 3.2 Accounts (From and To)

- Arrives from Pay or the Home quick action. One decision: confirm the two accounts, then Continue.
- Scene 168, title "Between my accounts". Sheet: two plain rows, label "From" / "To" (13 / 600 ink-3), account name and masked number 16 / 700, available balance 14 ink-3 below, chevron. "Swap" is a text link in accent on the "To" label line, 44 high. Hairline between the rows. No stepper, no bordered buttons.
- Pick list (From or To): the same rows with a radio on the right; selected row has the accent radio, not a tint.
- Error: both accounts the same: one coral line "Choose two different accounts." under the rows, with the icon. No box.
- Dock: Continue.

### 3.3 Amount

- Arrives from Accounts. The single decision: how much. Exit: Review (primary), back to Accounts.
- Scene 168, title "Between my accounts" on the sky, back button.
- Sheet, top to bottom: "From Everyday ••• 0001" and "To Savings ••• 0002" as two compact rows (label 13 ink-3 beside value 15 / 600, one line each, no icon, no hairline box); "Amount" label; the figure at 48 / 800 with the currency symbol at 0.58em, the caret in accent, no field border at rest (an accent underline 2 px, `--c-accent`, replaces the boxed field with the mint glow); the hint "S$5,000.00 available in Everyday" 14 ink-3.
- Keypad: 3x4, keys 52 high, ink numerals, no key backgrounds, pressed state `--c-arch`.
- Dock: Review, disabled until an amount exists. Disabled look: `--c-arch-line` fill, `--c-ink-2` text (4.5:1 or better).
- 390x844 budget: scene 140 visible, figure block about 244, keypad 208, dock 92. The button sits at about 750.
- States: empty "0" in ink-3 (not a placeholder word); typing; over the available balance: the hint turns into a coral line "More than the S$5,000.00 available." and Review stays disabled; decimals not allowed for a zero-decimal currency (the point key is disabled, as now). No text box for errors.
- Remove: the vertical stepper with check marks, the double-ring glow, "Next" step stub.

### 3.4 Review

- Arrives from Amount. One decision: move the money. Exit: sending (primary), back to Amount.
- Scene 168, title "Review".
- Sheet: label "You are moving", figure 48 / 800, then rows on hairlines: From (account, "From your account" below), To (account, "To your account" below), Arrives "Instantly", Fee "None". Labels left in 13 / 600 ink-3, values right-aligned 15 / 600. Rows 56 high.
- Dock: "Move S$200.00" (wording as built).
- States: sending request in flight: the button reads "Sending" and is disabled with the spinner in the button, nothing else moves. Failed to send (network): one coral line with icon above the dock, "We could not send this. Nothing was moved. Please try again." The button returns to "Move S$200.00". The same idempotency key is used on retry, as now.
- Remove: the mint tinted facts box (becomes two ordinary rows), the stepper, the second "From your account" duplicate styling.

### 3.5 Confirm it's you and Approve (light touch)

- Arrives from Review when the bank asks. One decision: approve with Face ID, or use a code.
- Scene 168 with the title; sheet holds the existing content in the same row grammar. "Approve this payment" lists Amount, To, Account as plain rows above the single primary "Approve with Face ID"; "Use a code instead" is a text link below. The code field is the underlined style from the sign-in sheet.
- Errors keep their current wording ("That did not match", "Too many tries", "This took too long"), each as a heading and one sentence, with "Start again" as the primary and no coral box. The refusal frame (3.7) is the model.
- Loading ("Getting ready", "Confirming"): the dock button with a spinner.

### 3.6 Sending

- Arrives from Review. No decision; it resolves itself. Exit: Receipt or Refusal.
- Scene 260 with the bumboat in view. Sheet: kicker "On its way" in accent 13 / 700 (plain text), heading "Moving S$200.00" (27 / 800), "to Savings ••• 0002" (ink-2). Three dots on a thin line: Checked (filled accent), Sent (accent ring with the pulse), Arrived (empty ring); labels 15 / 600 beside them. One live line in 13 ink-3: "Updating live" or "Checking for the result". No back button: the payment cannot be cancelled here.
- Slow: after the existing delay, one more sentence in ink-2: "This is taking longer than usual. Your money is safe, and the result will show here." No box.
- Motion: the pulse on the active dot only; it stops with reduced motion.
- No dock (nothing to press). The sheet still fills to the bottom.

### 3.7 Receipt

- Arrives from Sending. One action: Done, which returns to Home with new balances.
- Scene 200. A 56 px accent circle with a white check sits on the sheet's top edge, centred, with a 6 px paper ring. This is the screen's signature, and the one place the accent is large.
- Sheet: "Moved" 15 / 700 accent, the figure 48 / 800, "to Savings ••• 0002" 16 ink-2. Below, rows on hairlines: Time, From, To, "Everyday now", "Savings now", Reference. A row with no value is not drawn (no "—" rows). The reference row shows the payment reference (defect #61 is separate; the layout leaves the row ready and hides it until the data is there).
- Dock: Done.
- Loading balances (the refresh after completion): the two "now" rows appear when ready, not as skeletons; the layout does not jump because they sit last.
- Remove: the big mint ring behind the mark, the bordered white table (rows now sit directly on the sheet).

### 3.8 Refusals (same frame, already on the scene)

Arrives from Sending. Each refusal has one clear next step, a plain statement that the money did not move, and no box.

- Remove: the "Nothing was sent" pill (`.kick`: tinted, rounded). Replace with a 13 / 700 line in ink-2 with an amber dot (8 px) before it: "Your money was not moved." Remove the tinted refill box (`.reset`): the line becomes plain text with the clock icon in ink-3.
- Refill line carries a clock time: "Your limit refills at 12:00 am, in 16 h 20 min." (the bank time zone, from `resetsAt`).

| Case | Heading | Sentence | Primary | Secondary |
|---|---|---|---|---|
| Over daily limit, some left | "S$6,000 is more than today allows" | "You can still send S$2,800 to Savings today." | "Send S$2,800 now" | Change amount, Back to home |
| Over daily limit, none left | "You have used today's limit" | "Your limit refills at 12:00 am, in 4 h." | "Change amount" | Back to home |
| Per-payment limit | "S$6,000 is above the S$5,000 limit for one payment" | "Send S$5,000 or less." | "Change amount" | Back to home |
| Locked money | "Some of your money is locked" | "Locked money cannot be sent." | "Change amount" | "Open Money Lock" |
| Not enough money | "Not enough money" | "Everyday has S$150.00 available." | "Change amount" | Back to home |
| Payments paused | "This payment is paused" | "Payments are paused on your account." | "Back to home" | none |
| Anything else | "We could not move it" | "Something stopped this payment." | "Change amount" | Back to home |

- The per-payment case needs a reason code from the service that the app does not know today. The wording is ready; Vy builds it only if the contract names the code (ask the architect), otherwise it falls into "Anything else".
- Locked money keeps its three plain rows (balance, locked, available) on hairlines, with the available row in 700. The figures come from the existing reads.
- The gauge stays: sent today (ink-2), left (hatched green), the asked amount running past the limit (amber dashed outline). It is a picture of three labelled numbers, so colour is never the only signal. The "asked" label above the dashed end is 13 / 700 amber.
- Only the first sentence of a refusal comes from the bank; the rest is the app's wording above.

## 4. Acceptance criteria for Design Gate 3

I will review Vy's real screenshots at 1440x900 and 1440x1200 (desktop frame) and at 390x844 (phone), plus 360x640 for the short phone, in morning and night skies, and one pass in the other two. Screens to supply: Pay (loaded, loading, one method unavailable), Accounts, pick list, Amount (empty, typed, over available), Review (idle, failed to send), Step-up (Face ID, code, one error), Sending, Receipt, and each refusal in section 3.8. `npm run shots` refreshes `design/pwa-build/` at 390x844 and 1440x900; the 1440x1200 and 360x640 sets are added with a one-off run.

Pass only if every line holds:

1. **One product.** Walking Home, Pay, Amount, Review, Receipt, the scene, sheet radius, dock and type are visibly the same family. No screen shows the old mint ground (`--c-ground`) or a white bordered card.
2. **No badges.** No pill, chip, tag or bordered tinted text box anywhere on these screens. Status is type hierarchy, a dot, or plain text. `grep` for `chip`, `kick`, `facts`, `note`, `amber-tint`, `error-soft`, `mint` in the touched styles shows none applied to text boxes.
3. **Colour.** About 60 / 30 / 10 holds by eye; the accent appears once as the primary button per screen (plus the receipt mark). No new hex values: every colour is a token. Amber only on the limit; coral only on a failed send.
4. **Contrast.** Text 4.5:1 or better, UI edges and the gauge marks 3:1 or better, on all four skies and on the sheet. I measure with a script on the screenshots; the title on the sky at night is checked first. The disabled primary button text is 4.5:1 or better.
5. **Fold.** The primary action is fully visible without scrolling on 390x844 and 1440x900, and still pinned on 360x640.
6. **Sky is quiet.** Only the screen title and back button sit on the sky. Nothing overlaps the sun. No figure on the sky.
7. **Figures.** Money is tabular, never truncated, never raw (`S$5,000.00`, not `500000`). A long amount (S$1,234,567.89) fits at 360 wide.
8. **Copy.** Subtitles and sentences 10 words or fewer, one language per screen, no spec ids, no raw codes (`FUNDS_LOCKED`, `LIMIT_EXCEEDED`), no hollow "—" rows. Every refusal says the money was not moved and gives a next step. The refill line has a clock time.
9. **States.** Each state in section 3 exists and looks designed: loading skeleton on Pay, disabled and typed amount, failed send, slow sending, unavailable method, every refusal.
10. **Focus and touch.** Every control 44 px or larger, a visible 3 px accent focus ring, tab order follows the reading order, the keypad works from the keyboard, `prefers-reduced-motion` stops the pulse and the caret.
11. **Behaviour untouched.** The existing tests (`npm test`) pass unchanged and the journey test still passes; the diff touches markup and styles, not hooks or routes.
12. **1440x1200.** The phone column stays centred and unstretched, the backdrop fills the width, no empty white band above or below the column.

A "no" on 1, 2, 3, 4 or 8 returns the build. Anything else is a fix list with a second light pass.
