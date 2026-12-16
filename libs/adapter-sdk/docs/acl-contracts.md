# ACL contracts: reason codes and capability matrix

_Status: proposed with the `core-acl` and `payment-hub-acl` contracts, 9 Dec 2026. Decisions: D-079 (ACLs), D-080 (thin register, pattern A by default), D-081 (stand-in is the bank's), D-082 (sync up to the hub's acknowledgement, events after), D-083 (`validUntil`). Design: [payment flow design](../../../docs/architecture/payment-flow-design.md) section 7; [ADR-0008](../../../docs/adr/0008-channel-stops-at-payment-hub.md)._

| Contract | File | Consumer |
|---|---|---|
| `core-acl` (`/core/v1`) | [`api/core-acl.yaml`](../api/core-acl.yaml) | `payments` only |
| `payment-hub-acl` (`/hub/v1`) | [`api/payment-hub-acl.yaml`](../api/payment-hub-acl.yaml) | `payments` only |
| `fraud-adapter` (`/fraud/v1`, W102b, #203) | [`api/fraud-adapter.yaml`](../api/fraud-adapter.yaml) | `payment-process` only (`FraudPort`, `pay-scam-signals`, #304); internal, never relayed to a customer path |
| `payment-hub-acl` events (`payment-hub-acl.events.v1`) | [`api/events/payment-hub-acl.yaml`](../api/events/payment-hub-acl.yaml) | `payments` only |

## 1. Canonical reason codes

Every backend maps its hub's or core's codes to one canonical HORUS code and passes the ISO 20022 code it came from in `isoReasonCode`. `payments`, `payment-process` and the app see only the canonical code; the customer sees the plain-words text the notification rule set picks for it. A vendor code that has no row maps to `UNMAPPED`, is logged with the raw code, and counts as a failure the customer is told about in general terms.

| HORUS `reasonCode` | ISO 20022 code(s) | ISO name | Where it appears | Customer-facing sense |
|---|---|---|---|---|
| `CREDITOR_ACCOUNT_INVALID` | `AC01`, `AC03` | IncorrectAccountNumber, InvalidCreditorAccountNumber | Submit `422`, `rejected` | The recipient's account details are wrong |
| `CREDITOR_ACCOUNT_CLOSED` | `AC04` | ClosedAccountNumber | Submit `422`, `rejected`, `returned` | The recipient's account is closed |
| `ACCOUNT_BLOCKED` | `AC06` | BlockedAccount | Submit `422`, `rejected` | An account in the payment is blocked |
| `TRANSACTION_FORBIDDEN` | `AG01` | TransactionForbidden | Submit `422`, `rejected` | This payment is not allowed on the account |
| `INSUFFICIENT_FUNDS` | `AM04` | InsufficientFunds | Submit `422` (hub funds check, pattern A), `rejected` | Not enough money in the account |
| `AMOUNT_NOT_ALLOWED` | `AM02` | NotAllowedAmount | Submit `422`, `rejected` | The amount is above what the scheme allows |
| `LIMIT_EXCEEDED` | `AM14` | AmountExceedsAgreedLimit | Submit `422`, `rejected` | A bank limit was reached |
| `DUPLICATE_PAYMENT` | `AM05`, `DUPL` | Duplication, DuplicatePayment | Submit `422`, `rejected`, recall reason | The hub saw this payment already |
| `BANK_CODE_INVALID` | `RC01`, `RC04` | BankIdentifierIncorrect, InvalidCreditorBankIdentifier | Submit `422`, `rejected` | The recipient's bank is not recognised |
| `CREDITOR_ADDRESS_MISSING` | `BE04` | MissingCreditorAddress | Submit `422` (SWIFT) | The recipient's address is needed |
| `NAME_MISMATCH` | `BE01` | InconsistentWithEndCustomer | Submit `422`, `rejected` | The name does not match the recipient's account; no money moved (#442) |
| `INVALID_DATE` | `DT01` | InvalidDate | Submit `422` | The payment date is not valid |
| `INVALID_MESSAGE` | `FF01` | InvalidFileFormat | Submit `422`, `rejected` | A technical error; nothing was sent |
| `REGULATORY_REASON` | `RR04` | RegulatoryReason | `rejected` | Generic `PAYMENT_BLOCKED` text only (no tipping-off) |
| `CREDITOR_AGENT_TIMEOUT` | `AB01`, `AB05`, `AB06` | AbortedClearingTimeout, TimeoutCreditorAgent, TimeoutInstructedAgent | `rejected` | The recipient's bank did not answer in time |
| `CREDITOR_AGENT_OFFLINE` | `AB08` | OfflineCreditorAgent | `rejected` | The recipient's bank is not available |
| `CUT_OFF_PASSED` | none (HORUS; mapped from the vendor's cut-off codes) | | Submit `422`, `rejected` | Too late for today's cut-off |
| `FRAUD_SUSPECTED` | `FRAD`, `FR01` | FraudulentOrigin, Fraud | `rejected`, recall reason | Generic `PAYMENT_BLOCKED` text only (no tipping-off) |
| `NO_MANDATE` | `MD01` | NoMandate | `debit.advised` only (`DebitReasonCode`, a subset plus this code; the shared enum is unchanged in 1.x) | The company has no valid direct debit on this account (cancelled, expired or not approved) |
| `REQUESTED_BY_CUSTOMER` | `CUST` | RequestedByCustomer | Recall reason, `returned` | Returned at the request of a customer |
| `TECHNICAL_PROBLEM` | `TECH`, `MS03` | TechnicalProblem, NotSpecifiedReasonAgentGenerated | Recall reason, `rejected` | A technical problem at a bank |
| `NOT_RECEIVED_BY_HUB` | none (HORUS) | | `payments.order.failed.v1` after a `NOT_FOUND` with `final: true`, given only where the hub honours `validUntil` or the ACL never forwarded the order (D-083) | Your bank never received the payment; no money moved |
| `VALID_UNTIL_PASSED` | none (HORUS) | | Submit `422` | The payment reached the bank too late and was not sent |
| `NOT_SPECIFIED` | `NARR`, `MS02` | Narrative, NotSpecifiedReasonCustomerGenerated | `rejected`, `returned` | The payment could not be completed |
| `UNMAPPED` | any code with no row | | `rejected`, `returned` | The payment could not be completed |

**No tipping-off.** Every backend table maps sanctions, regulatory and fraud codes (`RR04`, sanctions holds, `FRAD`, `FR01`, and any vendor code with that meaning) to `REGULATORY_REASON` or `FRAUD_SUSPECTED`, and the notification rule set shows both only as the generic `PAYMENT_BLOCKED` text, as `pay-screening-v1` already does. A new vendor code of that kind is never mapped to a specific text.

Proxy registration codes (`/hub/v1/proxy-registrations`, all HORUS codes with no ISO 20022 source): `PROXY_ALREADY_REGISTERED` (422, the proxy is already linked at this bank), `PROXY_REGISTERED_AT_OTHER_BANK` (422, the proxy is linked at another participant; the customer removes it there first, and the other bank is not named), `PROXY_NOT_OWNED` (422, the registration belongs to another customer) and `PROXY_REGISTRATION_NOT_FOUND` (404).

Recall reasons sent on `POST /hub/v1/payment-orders/{endToEndId}:recall` are the camt.056 codes `DUPL`, `FRAD`, `TECH`, `CUST`, `AC03` and `AM09`; answers come back with the canonical code above.

## 2. Capability matrix

Each backend declares these capabilities. When a backend lacks one, the ACL compensates as described, or the bank profile switches the dependent feature off through its stage toggle (D-073). `payments` and `payment-process` never branch on the vendor. Vendor columns for real backends stay in [ADR-0008](../../../docs/adr/0008-channel-stops-at-payment-hub.md) as assumptions until a bank brings the backend.

| # | Capability | ACL | When the backend lacks it, the ACL... | Feature toggled off when it cannot compensate | `simulated` |
|---|---|---|---|---|---|
| 1 | Status push (webhook or queue) | hub | Polls `GET` status on the profile's interval until a final status and emits the same events | None | Yes; a poll-only mode is a control setting |
| 2 | Native idempotency (key or dedup on our end-to-end id) | hub, core | Writes our reference to its message log before the call and never resends a submission: a timeout is resolved by status query only. Only a backend with this capability may be resent to by the ACL, and never after `validUntil` | If there is no status query either: a timed-out submission goes to the four-eyes repair queue | Yes; an "old core" mode without it is a control setting |
| 3 | Status query by our reference | hub | None; required for the MVP | The bank cannot go live on the instant path | Yes |
| 4 | Honours `validUntil` (D-083) as a receipt deadline | hub | Records `validUntil` before forwarding and never forwards (first send or resend) after it. It never answers `NOT_FOUND` as final for a submission it forwarded: a submission sent in time can still land at the hub later (a call that timed out after receipt, an inbound queue, store-and-forward). For an order it holds no record of (`submissionSeen: false`) it answers `final: false`, and `payments` judges finality from its own `validUntil` | Final "not found": unresolved orders go to the four-eyes repair queue instead of `FAILED` with `NOT_RECEIVED_BY_HUB` | Yes; a "does not honour" mode is a control setting |
| 5 | Pending status (`PDNG`) and availability | hub | Answers availability from the bank's published windows; without `PDNG` the order stays `ROUTED` (or `UNKNOWN`) until the next status. With it, `PDNG` (acknowledgement, event or query) moves the order to `ROUTED` with `hubPending`, ranks equal to `ACCP`, and a later `ACCP`, `ACSP`, `ACSC` or `RJCT` still applies. A pending order past the stand-in deadline stays `ROUTED` and is raised to the bank, never `UNKNOWN` | None | Yes; an end-of-day window is a control setting |
| 6 | Holds or earmark API | core | Leaves the funds check to the hub (pattern A) | Channel hold for approval-pending and future-dated orders (pattern B) | Yes |
| 6a | Hub consumes a channel hold (`holdReference` on the submission) | hub | Says so on the acknowledgement, on the status query answer and on the `accepted` and `pending` events (`holdConsumedByHub: false`, #277); `payments` then releases the channel hold once the hub accepts the order (`ACCP`), so the customer is not earmarked twice | Pattern B for that hub, if its funds check counts our hold against the same order [VERIFY per bank] | Yes; a "cannot consume" mode is a control setting |
| 7 | Hold query by reference | core | Keeps the hold reference in the `payments` register and never retries a place blind; a `504` goes to repair | Pattern B | Yes |
| 8 | Money Lock lien with a release restriction (`/core/v1/liens`: place, release, list; #347) | core | None; a lien cannot be emulated in the channel | Money Lock (DBK-F-050) | Yes; a lien lowers available balance, is listed on the account apart from holds, is released only by naming its restriction (`STEP_UP`, `BRANCH`, `CORE_OPERATOR`), and the core refuses a debit from locked funds (`CORE_FUNDS_LOCKED`). Contract 1.3.0: a lien is accepted on a restricted or debit-blocked account (only `CLOSED` is refused), and a `COMPLIANCE` lien takes only `CORE_OPERATOR` and no expiry, locks the lesser of the credit and the available balance, and is released only with an `approvalReference`; `reference` is unique per account; an account with an active lien cannot be closed ([design](../../../docs/architecture/lien-contract-design.md)) |
| 9 | Reason codes | hub, core | Maps vendor codes in a backend table (section 1); unknown codes become `UNMAPPED` and are logged | None | ISO 20022 codes, mapped by the same table |
| 10 | Recall request | hub | None | Recall (DBK-F-052) | Yes; accepted and rejected answers are control settings |
| 11 | Proxy lookup and registration (register, list and remove a customer's own MOBILE, NRIC or UEN) | hub | None | PayNow by proxy, cross-border proxy payments; PayNow registration (DBK #295) | Yes; a live directory per tenant, seeded with MOBILE, UEN and NRIC entries at other banks; registration and removal change what lookups answer, and a control call renames an entry (#346) |
| 12 | Return events | hub | Polls returns where the hub offers an extract | Return notifications (customer still sees the credit in the core) | Yes |
| 13 | GIRO direct-debit mandates with eDDA (`/hub/v1/mandates`: list, get, approve, set-limit, reject, cancel; valid until cancelled (D-117), limit capped at the organisation's requested maximum (D-112); events `mandate.requested`, `mandate.changed`, `debit.advised`; #350) | hub | None; a mandate cannot be emulated in the channel | GIRO direct debit set-up and cancel (D-095, DBK #313, #314) | Yes; the control API raises a mandate request and a debit, raising a limit needs `stepUpReference`, a mandate of another customer is `404`, a freeze or close of the account suspends or cancels its mandates (`applyAccountStateToMandates`), a cancel while a collection is in flight makes that debit a dispute claim, a debit under a cancelled, suspended or never-approved mandate is refused `NO_MANDATE`, above the limit `LIMIT_EXCEEDED`, and an approved, limit-changed, rejected, cancelled or lapsed request is shown ([design](../../../docs/architecture/giro-mandate-contract-design.md)) |
| 14 | Read account entries with paging (`GET /core/v1/accounts/{accountId}/entries`, one account per call, date filter only; #349) | core | None; nothing is copied into the channel (DB-Q-08). A backend that keeps fewer than 12 months (D-116) returns `earliestAvailableDate` and the app says older entries are on statements | Receipt and activity list from the core (D-090) | Yes; the core simulator serves the bookings of the linked hub and its own hold captures as entries, with the hub reference as `reference`, the counterparty masked by the ACL (first letter of each word plus `***`, omitted if it cannot mask), the payer's note and the core's own description (both NFKC, stripped, cut at 35 code points, D-115), `REVERSAL` entries, an optional `customerId` ownership check (`404` on mismatch) and `Cache-Control: no-store`, newest first, paged by cursor, filtered by date and reference ([design](../../../docs/architecture/entries-and-hub-report-contract-design.md)) |
| 15 | Daily order report (`GET /hub/v1/order-reports`; #351) | hub | Reconciliation covers only orders `payments` knows, by status query (`CAPABILITY_NOT_SUPPORTED`) | Reconciliation view (M5) | Yes; the simulator reports its order log for a business date and service level with control totals and the settlement cycle, from a snapshot that lives 15 minutes from creation (1 to 30, at most 2 per tenant and date, reused), and a control call adds an order the ACL never forwarded (`submissionSeen: false`) |

## 3. Controls of the `simulated` backends

The `simulated` backends serve exactly the contracts above. A separate control API, for tests and demos only and never selected by a bank profile, scripts the cases of the payment flow design section 7 item 10 per `endToEndId` or per time window: late, lost, duplicate and out-of-order statuses; a submit that times out but was received; "not found" before and after `validUntil`, with a hub that does and does not honour `validUntil`; `PDNG` as acknowledgement, event or query answer during an end-of-day window, followed by `ACCP`, `ACSC` or `RJCT`; a return after settlement. Its contract is part of the simulated backend issue (#269), not of this contract set.

**One bank in the simulator (#348).** The two `simulated` backends can share one set of books. This is a simulator-only setting (`acl.payment-hub.simulated.core-link.enabled`), off by default and never selected by a bank profile.
- With it on, the simulated hub does the funds check of pattern A against the simulated core's available balance (balance less holds and liens), refusing with `AM04` when it is short.
- It books a payment that reaches `ACSC` as a debit keyed by the hub reference, and a return or an inbound credit as a credit keyed by its own reference. Each is booked once.
- The link uses the core simulator's control API (`adapters/core-acl/api/simulator-control.yaml`, scope `svc:core-acl.simulate`) and never a shared database. Each ACL still serves only its own contract, and the `/core/v1` contract keeps `payments` as its only consumer.

## 4. `fraud-adapter` (`/fraud/v1`, v0.1.0, #203)

`payment-process` calls it through `FraudPort` for the payee-risk and mule-list inputs of `pay-scam-signals` (#304).
- `POST /fraud/v1/mule-checks` answers `listed` and the list name. `POST /fraud/v1/payee-risk-assessments` answers a raw score from 0 to 100, the signal codes behind it and `muleListed`. Both are idempotent on `Idempotency-Key`; a replay returns the first answer, a changed body on the same key is `422`.
- **No leaks.** The cut-offs (`scam.warnScore`, `scam.holdScore`, D-103) are profile values applied by `payment-process`; the adapter carries none, and returns no band or rule detail. The score, signals and list name are server-side facts: `payments-bff`, the app and every customer path never relay them, and a held payment shows only the neutral call-back wording (D-105). Responses carry `Cache-Control: no-store`.
- **Mock.** `fraud-mock` (port 9093, `libs/adapter-sdk/mock-servers/fraud`) is seeded for the M2 demo: account `8888000001` and `8888000002`, mobile `+6591110001` and UEN `201900001MULE` are mule-listed (score 95); `7777000001` is reported by other banks (60); `6666000001` is a new account (35); a payee starting `5555` with SGD 10,000.00 or more adds 30. Everything else scores 5. Its control API (`/control/reset`, `/control/mode`, `/control/mule-list`) is for tests and demos only.
- **Tenant.** The tenant comes from the access token, never from a request field. One deployment serves one bank, so no request or response carries a tenant id.
- **Which endpoint.** `pay-scam-signals` (#304) calls `mule-checks` for the `mule listed` input and the list name, and `payee-risk-assessments` for the score and signals. `muleListed` on the risk result repeats the list answer so one call is enough when only the score path is used.
- **Open codes and versioning (0.1.0).** `RiskSignal` and `PayeeScheme` are open strings (`^[A-Z][A-Z0-9_]*$`); the known values sit in `x-extensible-enum`. A consumer treats an unknown signal as a generic signal and an unknown scheme as given, and never fails on either; the score still drives the decision. Changes are additive only: a new signal code or payee scheme is a minor version; removing or renaming a field or code is a new major version.
- **No body logging.** A real adapter must not log request or response bodies. `NRIC` is an allowed payee scheme, so a body can hold a national ID; send it only where the bank's data-sharing basis allows it.
