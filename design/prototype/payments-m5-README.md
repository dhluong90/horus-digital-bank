# Back-office shell and operations: M5 repair, trace and match

A clickable prototype of the operator screens in one back-office shell. It follows the back-office prototype (#40) and the M1 to M4 customer prototypes and uses the same tokens. Design issue: #326. Build issues: #327 (shell), #331 (screens). It covers:

- sign-in, then a Home that changes with the role (maker, checker, viewer)
- the repair queue and one repair case, resolved by a maker and approved by a checker
- a four-eyes approval with a before-and-after diff, including the M2 limit change and payment block
- search, a payment trace with the rule version behind each decision, and an audit evidence file
- the daily match of our orders to the hub status report

**Status:** first round, for the design critique and the review of Kiến and An. Build starts after the sign-off.

## How to open it

Open [payments-m5.html](payments-m5.html) in a browser. One file, no build step, loads only Google Fonts. Use a window at least 1280 px wide.

- Sign in as Aisha Tan (maker), Daniel Koh (checker) or Mei Ong (viewer). The areas in the left navigation change with the role.
- **Prototype screens** (bottom right, outside the product) jumps to any of the 24 screens. Add `?clean` to the address to hide it.
- Data is held in memory. **Start again from sign in** resets it.

| To see | Do this |
|---|---|
| Repair with approval | Sign in as Aisha, Repair queue, **Send for approval**. Sign out, sign in as Daniel, Approvals, **Approve** |
| A maker cannot approve | As Aisha, send for approval, then open Approvals |
| Reject with a reason | As Daniel, Approvals, **Reject** |
| Rule version | Search, Open the trace, pick a rule row |
| Evidence file | Trace, **Export evidence** |
| Match to repair | Match with the hub, **Open in repair** |
| Viewer blocked | Sign in as Mei, Home shows no repair queue |

## The journey

Every screen is reached from Sign in. The shell (tenant, role, breadcrumb, find box) stays on every screen after it.

```mermaid
flowchart LR
  SI["Sign in"]:::client --> H["Home by role"]:::client
  H --> RQ["Repair queue"]:::engine
  RQ --> RC["Repair case"]:::engine
  RC -->|"maker sends"| AP["Approvals"]:::wait
  AP -->|"checker approves"| DONE["Resolved, customer told"]:::host
  AP -->|"checker rejects"| RQ
  H --> AP
  H --> SE["Search"]:::client
  SE --> TR["Payment trace"]:::client
  TR --> EV["Audit evidence"]:::host
  RC -.-> TR
  H --> MA["Match with the hub"]:::client
  MA -->|"a difference"| RC
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef wait fill:#F1F3F2,stroke:#566D61,color:#16231F
```

## Layout: three panes

Every screen after sign-in has the same three panes beside a light left navigation (no dark sidebar).

| Pane | Width | Holds |
|---|---|---|
| Left, list | 304 px | The queue, filters, days or request list. One row selected, mint with a green bar. |
| Middle, detail | the rest | One case, diff, trace or match table, in cards on the mint ground. |
| Right, action | 328 px | The one decision, the four-eyes steps and the single primary button. |

Each pane scrolls on its own. The primary button of a screen sits in the right pane and is inside the first 900 px.

## Screens and the issues behind them

Images are in [payments-m5-screens/](payments-m5-screens/): every screen at 1440 by 900 and at 1440 by 1200, named `<size>-NN-name.png`.

| # | Screen | The one job | Issue | API it needs (proposed) |
|---|---|---|---|---|
| 01 | Sign in | Reach the shell with one account | #327 | Keycloak, role claims |
| 02 to 04 | Home: maker, checker, viewer | See your queues and what comes first | #327 | counts per queue |
| 05 | Repair queue and case | Choose one payment and decide | #328 | `GET /v1/repair/cases`, claim with a lease |
| 06 to 08 | Blocked, empty, loading | Know why nothing shows | #328 | 403 from the API |
| 09 | Sent for approval | See it waits for a checker | #328 | case status |
| 10 | Overseas past its deadline | Repair a payment from M6 | #336 | same queue |
| 11 | Approval with diff | Decide as the second person | #328, #327 | `GET /v1/approvals/{id}` |
| 12 | Reject with a reason | Send it back with words | #328 | `POST .../reject` |
| 13 | Maker cannot approve | See why Approve is off | #327 | 403 on own request |
| 14, 15 | Limit change, payment block | Approve M2 requests with a diff | #327, M2 | existing M2 requests |
| 16 | Approved | See two people agreed | #328 | audit event |
| 17, 18 | Search, no results | Find a payment by any detail | #329 | `GET /v1/payments/search` |
| 19, 20 | Trace: rule, hub message | See each step with its rule version | #329 | `GET /v1/payments/{id}/trace` |
| 21 | Trace, loading | Wait | #329 | same |
| 22 | Audit evidence | Export one payment as a file | #329 | `GET /v1/payments/{id}/evidence` (a file) |
| 23, 24 | Match: differences, all agree | Find what the hub and we disagree on | #330, #351 | `GET /v1/match/runs?day=` |

Wording of every status is a configurable table, the same approach as M4. The shell never shows a state code.

## Maker-checker on screen

Every action that changes money or a limit shows the same block, "Two people are needed":

1. **Prepared** by the maker, with the time (filled green dot with a tick).
2. **Approved** by a second person (amber ring while waiting, green when done, red cross when rejected).

Rules the screens follow:

- The maker's right pane says **You cannot approve your own request** and shows Approve disabled with the reason. The checker's own request is shown the same way.
- Only a checker sees **Approve** and **Reject**. A viewer sees the request and no buttons.
- Reject needs a reason, and the maker reads it.
- No repair action resubmits to the hub (D-082). The right pane says so in one line.
- The checker sees the same diff the maker prepared. Unchanged rows are plain, changed rows have the old value struck through and the new one on a mint tint, with an arrow, so colour is never the only cue.

## Roles

| Role | Sees | Can do |
|---|---|---|
| Maker | Home, Repair queue, Approvals (own requests), Search, Match | Claim a case, prepare a repair, prepare a limit or block request |
| Checker | the same areas | Approve or reject a request made by someone else |
| Viewer | Home, Search, Match | Read, trace, export evidence |

One sign-in and one audit trail for every role. The server enforces the roles; the screens only follow it. Opening a payment and every evidence export are logged with the name and the role.

## Styleguide

Same tokens as the back-office prototype and the customer app: white and mint-tinted white, one forest-green accent, Plus Jakarta Sans. One addition: a diff row and a four-eyes block, both built from existing tokens.

- **One hue, one meaning:** green for done, approved, selected and the one primary action. Amber for waiting for a person. Red only for refused, differs and errors. Grey for read-only and nothing to do.
- **No pill or chip badges.** Status is a 9 px dot and plain text. Counts in the navigation are plain numbers. Role names are plain text.
- **No dark sidebar.** The navigation is white; the active item is a sage tint with a 3 px green bar.
- **Elevation:** `--e1` rows, `--e2` cards, `--e3` the primary button, `--e4` and `--e5` the prototype menu and toast.
- **Type:** six sizes, line height 1.4 to 1.5, tabular figures for every amount and reference. One language (English).
- **Contrast:** body text on white and mint is at least 5:1; control borders 3:1; every status pairs a dot with words.

### Component states

| Component | Default | Hover | Selected or focus | Disabled | Error | Loading | Empty |
|---|---|---|---|---|---|---|---|
| List row | White, hairline | Pale mint | Mint, green bar | Not used | Not used | Grey skeleton rows | "Nothing here" |
| Primary button | Green, `--e3` | Deeper green | 3 px green ring | Grey, "why" line beside it | Not used | Not used | Not used |
| Option (action choice) | White, grey ring | Darker ring | Mint, green ring, dot | Not used | Not used | Not used | Not used |
| Four-eyes step | Hollow ring | Not used | Amber ring = waiting; green tick = done | Not used | Red cross = rejected | Not used | Not used |
| Diff row | Old struck, new on mint | Not used | Not used | Not used | Not used | Skeleton | "No changes" |
| Table row | White | Pale mint | Mint, green left bar | Not used | Not used | Skeleton | "Everything matches" |

## Decisions

1. **One shell, three panes everywhere** (D-093). Every area uses the same list, detail, action layout, so an operator learns one screen.
2. **The primary action lives in the right pane.** The middle pane is for reading; the right pane is for deciding. That is where the maker-checker block sits too.
3. **Home follows the role.** A maker sees oldest repairs first, a checker sees what waits for them, a viewer sees counts and a way to search.
4. **Approvals is one inbox** for repair resolutions, M2 limit changes and operator blocks. The diff component is the same for all three.
5. **The trace names the rule version.** A rule row opens "Pay Anyone limits, version 14, published 2 Dec 2026". That answers an audit question without a second tool.
6. **Match never changes anything.** It lists, links to repair and says so on screen (#330).
7. **No resubmit, anywhere.** Repair offers release, resolve with hub evidence, or raise a money case (D-082).
8. **Evidence export needs a reason and is logged.** The preview shows the fingerprint, so a changed file is visible.

## Rulings applied (D-124 to D-130)

- Claim: makers only, 15-minute lease. The list shows who holds a case and the time left. A checker reads and may release a lapsed lease.
- Hub response: stored and shown to the checker; the operator cannot type "settled".
- Operator block: both people read "lapses in 21 hours" as text.
- Hub-only payment (match): "Open a money case", owned by Payments Operations with Finance.
- Viewer export: allowed with a reason, names masked.

## Open questions for Mai

Ruled by Mai on 16 Dec 2026. Each answer is in [docs/decisions.md](../../docs/decisions.md).

1. **Who may claim a case?** A maker only, 15-minute lease (D-124).
2. **Operator block countdown.** Both people see the time left as text (D-129).
3. **Hub evidence.** A stored hub status response, confirmed by the next match (D-126).
4. **Missing on one side (match).** A money case owned by Payments Operations (D-127).
5. **Viewer export.** Yes, with a reason, masked names only (D-128).
6. **Reject.** Back to the queue, unclaimed, reason kept (D-125).
7. **Overseas in repair.** Red dot and first in line (D-130).

Follow-up for the prototype: show the lease time, the time left on a block, and the stored hub response on the case.

## Notes for the build

- Roles are enforced by the API (a 403 for a hidden area), not only by the navigation (#327).
- Claim uses a lease so two operators never open the same case; the left list shows who holds it.
- The trace is one call that returns process steps, rule decisions with rule set and version, hub messages and audit events in time order (#329).
- Evidence is a file with a fingerprint; the export event is an audit event.
- The match run is read-only and idempotent per day and tenant (#330).
- The prototype scales to 1280 px wide at least. Narrower windows are not designed; the back office is a desktop tool.

## Design critique (seven-point rubric)

**Verdict:** ready for frontend build once Kiến and An have reviewed it.

| # | Dimension | Result | Note |
|---|---|---|---|
| 1 | Emotional fit | PASS | Calm and plain. Amber is used only where a person is awaited. |
| 2 | Focal hierarchy | PASS | One amount or title per pane, one primary button, in the right pane. |
| 3 | 60-30-10 | PASS | White and mint dominate; green only on the primary action, selection and done. |
| 4 | Whitespace and density | PASS | Three panes, but each holds one thing. Every line under a title is 10 words or fewer. |
| 5 | Data | PASS | S$ with two decimals, tabular figures, masked names, rule versions shown. |
| 6 | Cohesion | PASS | Same tokens and component grammar as #40 and M1 to M4. |
| 7 | Micro-craft | PASS with notes | The right pane of Repair is full at 900 px but the button is visible. Narrow windows are not designed. |

**How this was checked:** a Playwright script opened all 24 screens at 1440 by 900 and at 1440 by 1200 with 0 page errors. A second script clicked through from sign in: Aisha sends a repair for approval, sees she cannot approve it, signs out; Daniel approves it; the match view opens the same case as resolved; Mei sees no repair area. The designer then read the images of sign-in, the three homes, repair, sent for approval, approval, reject, maker blocked, search, trace, evidence and match. This is the designer's own critique, not an independent review. Dark mode and Vietnamese are not drawn (English, light only).
