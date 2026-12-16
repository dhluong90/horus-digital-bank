# Simulator coverage: can the simulated bank play every payments demo?

_Status: check of 9 Dec 2026 (issue #288, red-team assumption 2 of [`docs/roadmap-payments.md`](../roadmap-payments.md)). Checked against `main` at `c757f36`: the contracts `libs/adapter-sdk/api/core-acl.yaml`, `payment-hub-acl.yaml` and `events/payment-hub-acl.yaml`, the control APIs `adapters/*/api/simulator-control.yaml` and the simulators `SimulatedHub` and `SimulatedCore`. Nothing was run; this is a read of contracts and code. Author: Kiến._

## 1. Verdict

**Nine gaps. The goal's kill criterion (more than two) is met, so M4 and M6 are to be re-planned by the product manager.** Eight gaps have a new issue (#346 to #353); the ninth is #275, which existed already. Each is an addition to a contract or a simulator, none changes the design (ADR-0008 holds). Gaps by milestone: M1 one, M2 two, M3 one, M4 two (one is #275), M5 one, M6 two.

What the simulators already play well, so it need not be built again: submit with a hub reference or a canonical reject, `ACTC`/`ACCP`/`PDNG`/`ACSP`/`ACSC`/`RJCT`, lost, late, duplicate and out-of-order statuses, a submit that times out but was received, `validUntil` honoured or not, end-of-day windows, recall requested and answered (accepted or refused, followed by a return), a return after settlement, proxy lookup, availability, core hold place, release and consume, core down and an old core.

Two gaps that are not obvious from the contracts, because each ACL is correct alone:

- The hub simulator and the core simulator are not connected. The hub never reads the core's balance (`AM04` comes only from a script) and a settled payment never debits the core. So "Money Lock refuses a transfer" and "the activity list shows the same entry from the core" would be faked (#348).
- Time is real. `SimulatedHub` delays steps by milliseconds on a real clock and `core-acl` uses `Clock.systemUTC()`. A SWIFT payment "over two days" cannot be shown (#353).

## 2. Scene by scene

Reading the "Calls" column: `hub:` is `/hub/v1`, `core:` is `/core/v1`, `sim:` is the control API of that simulator. "n/a" means the scene is inside `payments`, the process engine, the app or Keycloak and calls neither backend.

### M1 Pay Anyone in Singapore

| Scene (issue) | Calls | Result |
|---|---|---|
| Pay SGD 120 to an account at another bank, settles (#291) | `hub:submitPaymentOrder` (creditor `ACCOUNT`, service level `INSTANT`), then status push; `sim:scriptHubOrder` `SETTLE` | Covered |
| Hub rejects, or the answer is lost and recovered by query (#291) | `sim:scriptHubOrder` `REJECT_AT_SUBMIT`, `REJECT_AFTER_ACCEPT`, `LOST_STATUS`; `hub:getPaymentOrderStatus` | Covered |
| Pay a PayNow mobile or UEN after the name check; an unknown number refused (#292) | `hub:lookupProxy` with the seeded `MOBILE` and `UEN` entries; `404 PROXY_NOT_FOUND` | Covered |
| Pay by NRIC/FIN (#292) | `hub:lookupProxy` `NRIC`; the seeded directory had no NRIC entry. Now seeded: `S1234567D` | Covered by #346 |
| The hub's name differs at submit, so `PROXY_LOOKUP_MISMATCH` (#292) | needs the directory to change while running; `sim:setHubProxy` renames an entry | Covered by #346 |
| Scan an SGQR or PayNow QR carrying a UEN (#293) | decode is in `payments`; then `hub:lookupProxy` `UEN` (seeded `201912345K`) and `hub:submitPaymentOrder` | Covered |
| Add, rename, delete a payee; step-up on the first payment (#294) | n/a | n/a |
| Register my mobile, see the directory resolve it, remove it (#295) | `hub:registerProxy`, `hub:listProxyRegistrations`, `hub:removeProxyRegistration`, then `hub:lookupProxy`; `PROXY_REGISTERED_AT_OTHER_BANK` for a proxy held elsewhere | Covered by #346 |
| Own transfer (M0) | `hub:submitPaymentOrder`, `core:getCoreAccount` | Covered |

### M2 Limits and Scam Protection That Hold

| Scene (issue) | Calls | Result |
|---|---|---|
| A limit changed by maker-checker stops the next payment (#299, #300) | n/a (refused before any hub call) | n/a |
| Step-up and signing above SGD 3,000 (#301) | n/a (Keycloak and the simulated authenticator) | n/a |
| Cooling-off, duplicate warning, scam score (#302 to #304) | n/a; a hub duplicate is `REJECT_AT_SUBMIT` with `AM05` if needed | n/a |
| Kill switch and operator block; orders at the hub untouched (#305) | n/a | n/a |
| Screening hit holds the order (#305) | the screening mock plays `TRUE_HIT` and `POSSIBLE_HIT` (`libs/adapter-sdk/mock-servers/screening`) | Covered |
| Lock SGD 5,000 as a lien; unlock with step-up and a wait (#306) | `core-acl.yaml` has holds only; its text says liens are "a later operation" | Gap, #347 |
| A transfer from locked funds is refused by the core (#306, #309) | the hub simulator does not read the core's available balance | Gap, #348 (with #347) |

### M3 Pay Bills and Pay Later

| Scene (issue) | Calls | Result |
|---|---|---|
| Pay SGD 85 to SP Group with an account reference; SGD 400 to my own card (#310) | `hub:submitPaymentOrder` with creditor `ACCOUNT` and `remittanceInformation` for the reference; the hub picks the scheme | Covered |
| Scheduled payment runs on a simulated date and the limit check refuses it (#311) | the date is `requestedExecutionDate` on the submission; the checks and the simulated clock belong to `payments` (#311) | Covered; if the hub's business date must move with that clock, see #353 |
| Monthly payment makes three orders; skip one (#312) | `hub:submitPaymentOrder` three times | Covered |
| Approve an eDDA request with a SGD 300 limit; the hub shows the mandate active (#313) | no mandate call on either contract, no mandate event, nothing in the control API | Gap, #350 |
| Cancel the mandate; the hub refuses the next debit (#314) | as above | Gap, #350 |
| Debit advice alerts the customer (#313) | as above | Gap, #350 |

### M4 Customers Always Know Where Money Is

| Scene (issue) | Calls | Result |
|---|---|---|
| "We are checking" after a lost answer, then "sent" (#318) | `sim:scriptHubOrder` `LOST_STATUS`; `hub:getPaymentOrderStatus` | Covered |
| Hub pending wording (#318) | `sim:openHubWindow` `STAND_IN` or `QUEUING`, `pendingAs` `ACK`, `EVENT`, `QUERY` | Covered |
| Recall: operator approves, hub answers, outcome shown (#319) | `hub:requestPaymentRecall`, `hub:getPaymentRecall`, event `payment-hub.recall.answered.v1`; `sim:scriptHubOrder` `recallAnswer` | Covered |
| A payment is returned; order shows RETURNED; customer alerted (#320) | `sim:scriptHubOrder` `RETURN_AFTER_SETTLEMENT`; event `payment-hub.payment.returned.v1` | Covered |
| The return shows in history (#320) | the simulated core books nothing from the hub | Gap, #348 |
| The simulator credits SGD 50 to Satish; he is alerted (#321) | event `payment-hub.credit.received.v1` exists; no simulator call raises it | Closed by #275: `POST /hub/v1/simulator/credits` |
| Receipt and activity read from the core, cursor-paged (#322) | `core:getCoreAccount` only; no entries call | Gap, #349 (and #348 so entries exist) |

### M5 Repair, Trace and Match Payments

| Scene (issue) | Calls | Result |
|---|---|---|
| An UNKNOWN order is resolved as settled with the hub's evidence (#328) | `sim:scriptHubOrder` `LOST_STATUS` or `TIMEOUT_RECEIVED`; `hub:getPaymentOrderStatus` gives reference and status | Covered |
| Search a payment and see every step with rule versions (#329) | n/a (`payments` and the engine) | n/a |
| The hub shows settled where we show unknown; the match view lists it (#330) | `LOST_STATUS` makes the disagreement; there is no hub report to compare against, and the status query needs an order id we may not have | Gap, #351 |

### M6 Overseas: PayNow Cross-Border and SWIFT with FX

| Scene (issue) | Calls | Result |
|---|---|---|
| Quote USD 1,000 with rate, fees, SGD total and a 60-second expiry (#333) | `fxQuoteId` is on the submission, but no call produces a quote | Gap, #352 |
| An expired quote is refused (#333) | the contract says the hub refuses it; the simulator has no quotes | Gap, #352 |
| PayNow India or Malaysia: look up the name, pay with a quote (#334) | service level `XB_PAYNOW` and proxy types `VPA` and `FOREIGN_MOBILE` are in the contract; none is seeded | Gap, #352 |
| A payment above the corridor cap stops before submit (#334) | n/a (`payments` limits) | n/a |
| SWIFT to a US account with purpose and `chargeBearer` (#335) | `hub:submitPaymentOrder` with creditor `IBAN`, `purposeCode`, `chargeBearer`, service level `SWIFT`; `P2D` timeout from the profile | Covered once #352 gives the quote |
| Track the payment over a simulated two days (#336) | no tracking update in the events, and no way to move the simulator's clock | Gap, #353 |

### M7 Acceptance

| Scene (issue) | Calls | Result |
|---|---|---|
| A new payment type by profile only (#340) | an `INSTANT` order with another type code; no hub change | Covered |
| Fault scenes: no hub answer, hub reject, return after settle (#341) | `NOT_RECEIVED`, `TIMEOUT_RECEIVED`, `REJECT_AT_SUBMIT`, `RETURN_AFTER_SETTLEMENT` | Covered |
| Fault scenes: inbound credit, eDDA request, FX quote expiry (#341) | | Gaps, #275, #350, #352 |
| Core down; an old core without native idempotency (#341) | `sim:setCoreMode` | Covered |

## 3. Gap list

| Gap | Needed by | Issue |
|---|---|---|
| PayNow proxy registration, NRIC seed, directory that can change | M1 (#292, #295) | #346 (closed by its pull request) |
| Core lien (place, release, list) | M2 (#306) | #347 |
| Hub and core share one balance (funds check, debit on settle, credit on return and inbound) | M2 (#306, #309), M4 (#320, #322) | #348 |
| Core account entries with paging | M4 (#322) | #349 |
| Inbound credit trigger in the hub simulator | M4 (#321) | #275 (existing) |
| GIRO mandates and eDDA calls, events and simulator | M3 (#313, #314) | #350 |
| Hub status report for a business day | M5 (#330) | #351 |
| FX quotes and cross-border seeds | M6 (#333 to #335) | #352 |
| Simulator clock and overseas tracking events | M6 (#336) | #353 |

## 4. Consequence for the plan

The roadmap's kill criterion is met: nine gaps, not two, and the product manager is told. Three points for the re-plan, from the architect:

1. M4 and M6 each depend on two gap issues, so they cannot start until those merge. M2 and M3 have two and one; M5 has one.
2. The gap issues are small and independent (each changes one contract file, its simulator and the capability matrix), so they can run in parallel with M1. They are a contract-and-simulator slice per milestone, not a design change. No gap needs a new ADR; #348 needs a one-paragraph design note in its pull request (the hub simulator calls the core simulator's control API, never its database).
3. Two of the nine (#348, #353) are "the simulators are not one bank and have no clock" and would have made four demo scenes fake. They are the reason to keep this check before M2.

The ledger-era issues #160 to #219 are checked against the M1 to M7 issues separately (comment on #288).
