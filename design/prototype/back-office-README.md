# Back-office prototype: maker-checker for Harbour Bank staff

A clickable prototype of the staff back office. Bank staff change payment limits, add billers and block customers' payments, and every change needs a second person to approve it. It shares the customer app's look (white and light mint, forest-green accent, Plus Jakarta Sans, rounded tiles) and takes its layout from the product owner's admin-dashboard reference. **Status: for the product owner's review before any build.**

## How to open it

Open [back-office.html](back-office.html) in a desktop browser. It is one file with no build step. It needs an internet connection only for Google Fonts (Plus Jakarta Sans). Without one, it falls back to system fonts.

- Sign in as **Ravi Nair (maker)** or **Grace Lim (checker)** by picking a demo staff card, then **Sign in with security key**.
- Switch user at any time from the role pill at the top right (`MAKER` or `CHECKER`).
- State lives in memory only. Reload the page to start the demo again.
- Built for 1440 px wide. At 1024 px the left navigation collapses to icons. The bell at the top opens operational notifications (a change submitted, approved, a biller live, a customer's payments blocked).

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

All are in [back-office-screens/](back-office-screens/), taken with Playwright at device scale 1 after clicking through each journey in order. Files ending in `-1200` are the same state at 1440 by 1200. Files starting with `w1024` check the 1024 px layout. `j1-04-notifications-open` shows the bell popover.

That is 52 images: 1440 by 900 for every step of the six journeys, 1440 by 1200 for the key screens (sign-in, both homes, notifications, limit effect, checker review, biller form states, payment types, both traces), and five at 1024 by 768 (home, approvals, payment types, trace, add a biller).

## What the prototype shows

- **Maker and checker look different.** The maker's avatar is outlined and the role pill is pale green. The checker's avatar and pill are solid deep green. The checker's home asks "Waiting for your approval" with a **Review next** button. The maker's home offers **Start a change**. Checkers cannot submit changes, and makers cannot approve.
- **A maker cannot approve their own change.** When Ravi opens his own change, Approve is greyed with a lock and the line reads "You made this change, so you cannot approve it." Ravi can only withdraw it.
- **The approval shows what changed.** A three-column table gives the field, its value now and its value after approval. Changed rows are tinted and carry a green edge on the new value, and a limit change shows the difference (for example, "−S$2,000.00"). Underneath, "In plain words" says what customers will notice.
- **The steps are the status.** Every change shows Drafted, Submitted, Checker review and Live as green steps: done steps are solid with a check, the current step is a ring, and steps still to come are pale.
- **Reference formats appear as examples.** The maker builds the format from pieces ("2 letters", "8 digits") and sees `AB12345678`. They can test a real reference: `AB12345678` passes and `12345` is rejected with the reason.
- **A live preview of the customer app.** While adding a biller, the right panel shows how the biller list will look to customers.
- **Rules in force read as sentences.** Each payment type lists its limits, extra check, fees, route, screening and alerts, with each rule's version and the date it took effect. After Grace approves the limit change, PayNow shows S$3,000.00 under version 5, effective "today".
- **Home.** A deep-green card shows how many approvals wait, four KPI cards (payments today, rejected today, changes approved this week, average time to approve), the approvals queue as a table, and a seven-day payments bar chart with today highlighted. The bell shows operational notifications with an unread dot.
- **Trace.** A vertical line has ten stops. Stops where a rule decided something are filled and carry a rule-and-version tag with the decision. The rejected example turns red where it stopped, and the stages after it show as dashed and "Not reached". Ledger and core banking status sit in the right column.

## Tokens

Every colour, font, size, space, radius and shadow is a CSS custom property at the top of `back-office.html`. The values match the customer app.

| Group | Tokens |
|---|---|
| 60 neutral | `--ground #F6FAF7`, `--surface #FFFFFF`, `--subtle #F3F9F5`, `--wash #EEF7F2`, `--line #E3ECE6`, `--line-strong #7D9A8B` (control borders, 3.06:1) |
| 30 structure | `--ink #0D2A1E`, `--ink-2 #355043`, `--ink-3 #566D61`, `--deep #0A4A32`, `--pale #E4F3EA`, `--tint #CDE8D9`, `--chart #5E9A80` (chart bars, 3.28:1) |
| 10 interaction | `--accent #0F6B47`, `--accent-hover #0A4A32`, 3 px green focus halo |
| Attention | `--attn-ink #7A4F00` on `#FDF1D3`: "waiting for checker", count badges, warnings only |
| Error and reject | `--err #B42318` on `#FDECEA`: Reject buttons, rejected changes, failed stages only |
| Approved and live | `#0A4A32` on `#E4F3EA`, always with a check icon and the word |
| Blocked | Solid ink chip with a lock, so a block reads as a deliberate control, not an error |
| Type | Plus Jakarta Sans 400 to 800; sizes 32 / 24 / 16 / 14 / 13 / 12; body line height 1.5; tabular figures |
| Space | 4, 8, 12, 16, 20, 24, 32, 48 |
| Radius | card 20, tile 14, control 12, pill 999 |
| Elevation | `--e1` card, `--e2` hover, `--e3` sticky, `--e4` menu and popover, `--e5` side panel over a scrim |

The shell is a 248 px white sidebar (collapsing to icons at 1240 px and below) and a 68 px top bar. The active menu item is a solid deep-green pill.

## Design critique (seven-point rubric)

How this was checked: all 52 screenshots were taken after a scripted click-through of every journey. Sign-in, both homes, the limit form, the maker-locked change, the checker review, the reject box, the biller form, the checker's biller review, the live biller, the block panel, the blocked customer, both PayNow and Bill payment rules, both traces, the notifications popover and all five 1024 px screens were opened and read. The script checked every screen for horizontal overflow and found none, and found no script errors. One theme, English only, as the brief asks. The designer of the work did this self-review; it is not an independent review.

Fixed during review: the trace breadcrumb ran under the bank pill (the payment reference was removed from it and long crumbs now truncate). "HARBOUR BANK" wrapped to two lines in the navigation. On sign-in, a map label crossed a dashed line. The rail after a rejected stage stayed solid; it is now dashed. Toasts covered content in the screenshots, so they are removed before capture. "From mobile app" was corrected to "from the mobile app". After approval, the route stop said "Checker review" and now says "Approved". The checker's home offered "Start a change"; it now shows look-up actions, and the change forms are locked for checkers.

**Verdict:** Approved for the product owner's review. **Impression:** a calm, light operations desk that is clearly the same bank as the customer app, and two people can see at a glance whose turn it is.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Mint-white ground, deep-green ink and generous space feel calm and accountable |
| 2 | Focal hierarchy | PASS | One focal element per screen: the approvals count on the hero card, the before-and-after values, the diff, the payment status or the trace line. The main action is above the fold at 1440 by 900 on every screen, including at 1024 px |
| 3 | 60-30-10 | PASS | Green for interaction and approved or live (approved always carries a check and a label), amber only for waiting, red only for reject and error |
| 4 | Whitespace | PASS | Card padding 20 px. Empty "Now" cells collapse to "—" |
| 5 | Data | PASS | Every amount is formatted S$ with tabular figures. There are no raw codes, patterns or JSON, and every rule value reads as a sentence |
| 6 | Cohesion | PASS | Same shell, breadcrumb, radius ladder, tiles and buttons on all 13 screens; matches the customer app |
| 7 | Micro-craft | REVISE (low) | Two open items: the category and bank selects use the browser's native arrow, and at 1024 px the reference-format piece buttons wrap to a second row. Neither blocks the review |

## Notes and open questions

- The seed customer who was also called Ravi Nair is now Rohan Pillai, so the maker no longer clashes with a customer. The block journey still uses Tan Wei Jie. The customer lines in the main program documents (business flows and features list C-1002) still say Ravi Nair and need the same rename.
- Figures such as "1,284 customers capped" are illustrative.
- The prototype treats blocks like any other change: they wait for a checker. Should an urgent block (a customer reporting a scam) apply at once and only need approval afterwards? That is a business decision to make before the build.
- The business date is Tuesday 1 December 2026, the date in the demo seed.
