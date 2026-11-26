# Back-office prototype: maker-checker for Harbour Bank staff

A clickable prototype of the staff back office. Bank staff change payment limits, add billers and block customers' payments, and every change needs a second person to approve it. It uses the customer app's brand, direction B "Harbour Line", reworked as a light, calm desktop tool. **Status: for the product owner's review before any build. Direction B is still waiting for the product owner's formal pick.**

## How to open it

Open [back-office.html](back-office.html) in a desktop browser. It is one file with no build step. It needs an internet connection only for Google Fonts (Archivo and Public Sans). Without one, it falls back to system fonts.

- Sign in as **Ravi Nair (maker)** or **Grace Lim (checker)** by picking a demo staff card, then **Sign in with security key**.
- Switch user at any time from the role pill at the top right (`MAKER` or `CHECKER`).
- State lives in memory only. Reload the page to start the demo again.
- Built for 1440 px wide. At 1024 px the left navigation collapses to icons.

## Journeys and screens

```mermaid
flowchart LR
  SI["Staff sign-in"] --> H["Home<br/>pending approvals, payment types in force"]
  H --> L["Change a limit<br/>maker"]
  H --> B["Add a biller<br/>maker"]
  H --> C["Customer<br/>block or unblock"]
  L --> SUB["Sent for approval"]
  B --> SUB
  C --> Q
  SUB --> Q["Approvals<br/>side-by-side review"]
  Q -->|"maker opens own change"| LOCK["Approve locked<br/>withdraw only"]
  Q -->|"checker approves"| LIVE["Live<br/>rules, biller or block in force"]
  Q -->|"checker rejects with reason"| REJ["Rejected<br/>nothing changed"]
  LIVE --> T["Payment types and rules in force"]
  H --> TR["Trace a payment<br/>ten stages, rule versions, ledger and core"]
```

Each screen keeps the same frame: the left navigation shows where you are, the top bar shows the breadcrumb, the bank, the business date and the signed-in role. Each screen has one main job and one main action, and that action sits above the fold at 1440 by 900.

| # | Screen | Arrives from | One job | Exit |
|---|---|---|---|---|
| 1 | Staff sign-in | Opening the app, sign-out | Prove who you are | Home |
| 2 | Home (maker) | Sign-in, Home in the navigation | See what is waiting, start a change | Approvals, a change form |
| 3 | Home (checker) | Sign-in, switch user | See what waits for you | Review next |
| 4 | Change a limit | Home, Limits, Payment types | Propose one new limit value | Sent for approval |
| 5 | Sent for approval | Submit on any change | Know where the change is | View the change, Home |
| 6 | Approvals | Navigation, Home rows, Review next | Compare now and after, then decide | Approved or Rejected |
| 7 | Billers | Navigation | See billers and their status | Add a biller, biller detail |
| 8 | Add a biller | Home, Billers | Describe a new biller | Sent for approval |
| 9 | Biller detail | Billers list | Confirm it is live | All billers |
| 10 | Customers | Navigation, Home | Find a customer | Customer |
| 11 | Customer | Customers list | See whether payments are on, block or unblock | Block or unblock panel, Approvals |
| 12 | Payment types and rules in force | Navigation, Home table | Read every rule value that applies now | Change a limit |
| 13 | Trace a payment | Navigation, top search | Follow one payment through ten stages | Another recent payment |

### Screenshots

All are in [back-office-screens/](back-office-screens/), taken with Playwright at device scale 1 after clicking through each journey in order. Files ending in `-1200` are the same state at 1440 by 1200. Files starting with `w1024` check the 1024 px layout.

| Journey | Screens at 1440 by 900 | Also at 1440 by 1200 |
|---|---|---|
| 1 Sign-in and home | 3: `j1-01-sign-in`, `j1-02-home-maker`, `j1-03-home-checker-empty` | `j1-02` |
| 2 Change a limit, maker then checker | 9: form, effect explained, sent, maker cannot approve, checker home, reject with reason, rejected, side-by-side review, approved | `j2-02`, `j2-05`, `j2-08` |
| 3 Add a biller, maker then checker | 8: empty form, reference rejected, reference accepted, sent, checker review, approved, billers list live, biller live | `j3-02`, `j3-03`, `j3-05` |
| 4 Block and unblock a customer | 9: customers, payments on, block panel, waiting, checker review, blocked, unblock panel, checker review, restored | none |
| 5 Payment types and rules in force | 2: PayNow (showing the newly approved limit), Bill payment | `j5-01` |
| 6 Trace one payment | 2: arrived, rejected over limit | `j6-01`, `j6-02` |
| 1024 px check | 5: home, payment types, trace, approvals, add a biller | not applicable |

That is 33 screens at 1440 by 900, 10 at 1440 by 1200 and 5 at 1024 by 768: 48 images in total.

## What the prototype shows

- **Maker and checker look different.** The maker's avatar is outlined and the role pill is pale blue. The checker's avatar and pill are solid harbour ink. The checker's home asks "Waiting for your approval" with a **Review next** button. The maker's home offers **Start a change**. Checkers cannot submit changes, and makers cannot approve.
- **A maker cannot approve their own change.** When Ravi opens his own change, Approve is greyed with a lock and the line reads "You made this change, so you cannot approve it." Ravi can only withdraw it.
- **The approval shows what changed.** A three-column table gives the field, its value now and its value after approval. Changed rows are tinted and carry a blue edge on the new value, and a limit change shows the difference (for example, "−S$2,000.00"). Underneath, "In plain words" says what customers will notice.
- **The line is the status.** Every change shows Drafted, Submitted, Checker review and Live as stops on a line, as in the customer app. The current stop has the marigold "you are here" dot, and stops still to come sit on a dashed line.
- **Reference formats appear as examples.** The maker builds the format from pieces ("2 letters", "8 digits") and sees `AB12345678`. They can test a real reference: `AB12345678` passes and `12345` is rejected with the reason.
- **A live preview of the customer app.** While adding a biller, the right panel shows how the biller list will look to customers.
- **Rules in force read as sentences.** Each payment type lists its limits, extra check, fees, route, screening and alerts, with each rule's version and the date it took effect. After Grace approves the limit change, PayNow shows S$3,000.00 under version 5, effective "today".
- **Trace.** A vertical line has ten stops. Stops where a rule decided something are filled and carry a rule-and-version tag with the decision. The rejected example turns red where it stopped, and the stages after it show as dashed and "Not reached". Ledger and core banking status sit in the right column.

## Tokens

Every colour, font, size, space, radius and shadow is a CSS custom property at the top of `back-office.html`.

| Group | Tokens |
|---|---|
| 60 · neutral | `--ground #F6F4EF`, `--surface #FFFFFF`, `--subtle #FAF9F6`, `--line #E4E1D8`, `--line-strong #76878F` (control borders, 3.6:1) |
| 30 · structure | `--ink #072536`, `--ink-2 #38505E`, `--ink-3 #53666F`, `--deep #0A3D57`, `--pale #EAF2F6`, `--tint #D5E6EE` |
| 10 · interaction | `--accent #0B5E83`, `--accent-hover #0A3D57`, `--accent-soft #EAF2F6`, `--focus-ring` 3 px harbour halo |
| You are here | `--here #F2A900`, always with an ink ring, only on the current stop of a line |
| Attention | `--attn-ink #7A4F00` on `--attn-bg #FDF1D3`: "waiting for checker", count badges, warnings only |
| Error and reject | `--err #B42318` on `--err-bg #FDECEA`: Reject buttons, rejected changes, failed stages only |
| Approved | `--ok #1D6F42` on `--ok-bg #E3F3E8`: Approved and Live (approved and in force) only |
| Blocked | Solid `--ink` chip with a lock, so a block reads as a deliberate control rather than an error |
| Type | `--font-disp` Archivo (wide, for headings, amounts and caps labels), `--font-sans` Public Sans; sizes 32 / 24 / 16 / 14 / 13 / 12; body line height 1.5 |
| Space | 4, 8, 12, 16, 20, 24, 32, 48 |
| Radius | card 12, tile 10, control 8, pill 999 |
| Elevation | `--e1` card, `--e2` hover, `--e3` sticky, `--e4` menu, `--e5` side panel over a scrim |

The shell is a 236 px navigation (72 px at 1240 px and below) and a 60 px top bar.

## Design critique (seven-point rubric)

How this was checked: all 48 screenshots were taken after a scripted click-through of every journey. Sign-in, both homes, the limit form, the maker-locked change, the checker review, the reject box, the biller form, the checker's biller review, the live biller, the block panel, the blocked customer, both PayNow and Bill payment rules, both traces and all five 1024 px screens were opened and read. The script checked every screen for horizontal overflow and found none, and found no script errors. One theme, English only, as the brief asks. The designer of the work did this self-review; it is not an independent review.

Fixed during review: the trace breadcrumb ran under the bank pill (the payment reference was removed from it and long crumbs now truncate). "HARBOUR BANK" wrapped to two lines in the navigation. On sign-in, a map label crossed a dashed line. The rail after a rejected stage stayed solid; it is now dashed. Toasts covered content in the screenshots, so they are removed before capture. "From mobile app" was corrected to "from the mobile app". After approval, the route stop said "Checker review" and now says "Approved". The checker's home offered "Start a change"; it now shows look-up actions, and the change forms are locked for checkers.

**Verdict:** Approved for the product owner's review. **Impression:** a calm, orderly operations desk that is clearly the same bank as the customer app, and two people can see at a glance whose turn it is.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Light paper ground, harbour ink and generous space feel calm and accountable |
| 2 | Focal hierarchy | PASS | One focal element per screen: the approvals count, the before-and-after values, the diff, the payment status or the trace line. The main action is above the fold at 1440 by 900 on every screen, including at 1024 px |
| 3 | 60-30-10 | PASS | Blue only for interaction, amber only for attention, red only for reject and error, green only for approved and live. Marigold appears once per line as "you are here" |
| 4 | Whitespace | PASS | Card padding 20 px. Empty "Now" cells collapse to "—" |
| 5 | Data | PASS | Every amount is formatted S$ with tabular figures. There are no raw codes, patterns or JSON, and every rule value reads as a sentence |
| 6 | Cohesion | PASS | Same shell, breadcrumb, line motif, radius ladder and buttons on all 13 screens; matches direction B |
| 7 | Micro-craft | REVISE (low) | Two open items: the category and bank selects use the browser's native arrow, and at 1024 px the reference-format piece buttons wrap to a second row. Neither blocks the review |

## Notes and open questions

- The seed data has a customer named Ravi Nair, and the brief makes Ravi Nair the maker. So that the maker does not block himself, the block journey uses customer **Tan Wei Jie**. The seed or the staff name should change before the build.
- Figures such as "1,284 customers capped" are illustrative.
- The prototype treats blocks like any other change: they wait for a checker. Should an urgent block (a customer reporting a scam) apply at once and only need approval afterwards? That is a business decision to make before the build.
- The business date is Tuesday 1 December 2026, the date in the demo seed.
