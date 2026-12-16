# Core entries read and hub daily order report

_Author: Kiến (program architect). Date: 16 Dec 2026. Issues: #349 (blocks #322, M4) and #351 (blocks #330, M5). Contracts: [`core-acl.yaml`](../../libs/adapter-sdk/api/core-acl.yaml) 1.4.0 and [`payment-hub-acl.yaml`](../../libs/adapter-sdk/api/payment-hub-acl.yaml) 1.2.0, both additive. Capability rows 14 and 15 of [`acl-contracts.md`](../../libs/adapter-sdk/docs/acl-contracts.md). Hub simulator control 1.3.0. This branch is stacked on #347 and #350 (core-acl 1.3.0 and hub 1.1.0), which merge first. Sources: D-115 (payer's note), D-116 (12 months, 20 per page) and D-117 (no direction filter), taken from the M3 and M4 designs (#501) and its architecture review. Builds on D-090 and DB-Q-08: the core is the book of record and nothing is copied into a channel database._

## 1. #349: read account entries

`GET /core/v1/accounts/{accountId}/entries` returns `{data, nextCursor, hasNext}` (AP-11): newest first by `postedAt`, `entryId` as tie-breaker, so new bookings cannot make a page repeat or skip. Filters are `from` and `to` (booking dates, at most 366 days) and `reference` (exact). An entry has `direction`, `amount` as Money, `entryType` (`PAYMENT`, `HOLD_CAPTURE`, `RETURN`, `CREDIT`, `FEE`, `OTHER`), the dates, `reference`, `endToEndId`, `holdId`, `counterpartyNameMasked`, `payerNote` (at most 35 characters), `description` (the core's own text for interest, salary and the like) and `balanceAfter`. The page carries `earliestAvailableDate`, so a core that keeps less than the 12 months of D-116 says so. There is **no direction filter** (D-117); the app reads `direction`. Filters stay `from`, `to` and `reference`. `reference` is the match key to an order: the hub reference of a settled payment.

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer
  participant BFF as payments-bff
  participant PAY as payments
  participant CA as core-acl
  participant CORE as Core (simulated)
  C->>BFF: open activity list
  BFF->>PAY: GET activity, session of the customer
  PAY->>CA: GET /core/v1/accounts/{id} (owner check)
  CA-->>PAY: account, customerId
  Note over PAY: customerId differs from the session: 404, no entries call
  PAY->>CA: GET /core/v1/accounts/{id}/entries?limit=20
  CA->>CORE: read bookings
  CORE-->>CA: entries, newest first
  CA-->>PAY: page, nextCursor
  Note over PAY: join to orders by reference, no copy stored
  PAY-->>BFF: activity with order status
  BFF-->>C: list, "settled" matched to the core entry
```

No database transaction is open during either call (T-07); the call is a read and `payments` writes nothing.

**Controls.**

| Concern | Rule |
|---|---|
| Idempotency | A read; repeatable, no key. A cursor is a position, not a resource. |
| Error and timeout | `404 CORE_ACCOUNT_NOT_FOUND`; `422 VALIDATION_FAILED` for `from` after `to`, a range over 366 days, or a cursor of another account or filter. `503` and `504` are not an empty list: the caller shows "unavailable", never a stale copy, because the core is the only source. Fail closed: with no answer, no receipt is shown as settled. |
| Tenancy and ownership | The tenant comes from the token only (AP-17). The call does not check the account's owner; `payments` compares `customerId` of `getCoreAccount` with the session before it calls. A test in `payments` covers another customer's account id. |
| Personal data | `counterpartyNameMasked`, `payerNote` and `description` are personal data. They are shown to the owner, never logged and never put in an event. |
| Payer's note (D-115) | Free text from another person. `core-acl` strips control and markup characters and cuts it at 35 characters before it returns, so no caller can receive a longer one; the app escapes it and shows it on the detail screen only. It is **not added to `payment-hub.credit.received.v1`**: `HubCreditAdvice` keeps AP-20 (no personal data beyond what the alert needs), so the note can reach no push, alert or log through the event. |
| One account per call | The path names one account. Activity over several accounts is a decision for #322 (section 3): either an `accountId` parameter on the BFF, or `payments` fans out and merges with its own cursor. |
| Match | An unknown `reference` is an empty page, never an error. Several entries can share one reference (a debit and its fee); the caller matches on `reference` and `entryType`. |

**Simulator.** The core simulator already books a debit or credit through `bookCoreEntry` (#348) and consumes a hold through `consumeCoreHold`. Each is also an entry: a settled payment is a `PAYMENT` debit under the hub reference, a hold consumed is `HOLD_CAPTURE` with `holdId`, a return is a `RETURN` credit, an inbound credit is a `CREDIT`. Entries have `ENT-` ids in booking order, and `balanceAfter` is filled. Demo: pay SGD 120, open the list, the payment shows as an entry from the core with the hub reference that matches the order. Tests: paging over more than one page with an entry booked between pages, the date filter on both ends, the reference match, a foreign tenant's account (`404`).

## 2. #351: the hub's daily order report

`GET /hub/v1/order-reports?businessDate=&serviceLevel=&cursor=&limit=` returns the hub's orders for a day: `endToEndId`, `hubReference`, `hubStatus`, `reasonCode`, `amount`, `serviceLevel`, `statusAt` and **`submissionSeen`**, which is true when this ACL's message log holds the submission. An order the ACL never forwarded shows with `false`, and `payments` compares the report with its own orders, so a missing order on our side shows.

```mermaid
sequenceDiagram
  autonumber
  participant OP as Operator (reconciliation view)
  participant PAY as payments
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  OP->>PAY: run match for 16 Dec
  PAY->>HA: GET /hub/v1/order-reports?businessDate=2026-12-16
  HA->>HUB: report for the day
  HUB-->>HA: orders
  HA-->>PAY: page 1, snapshotId S1, nextCursor
  loop until hasNext is false
    PAY->>HA: GET ...&cursor=(carries S1)
    HA-->>PAY: next page, same snapshot
  end
  alt a page fails or S1 expired
    HA-->>PAY: 504 or 410 REPORT_SNAPSHOT_EXPIRED
    Note over PAY: the run ends with no result, never "missing" from a part
  end
  rect rgba(232, 245, 233, 0.6)
    Note over PAY: TX store the match result and audit event, after all pages are read
  end
  PAY-->>OP: matched, mismatched, missing on our side
```

**Controls.**

| Concern | Rule |
|---|---|
| Consistency | Pages are one snapshot (`snapshotId` in every cursor): a settlement during the run cannot hide or double an order. Order is `hubReference` ascending. A cursor kept past the snapshot's life is `410 REPORT_SNAPSHOT_EXPIRED`. |
| Closed day | `businessDateClosed: false` means the report can still change; a gap is then not final. |
| Idempotency | A read; repeatable, no key. |
| Error and timeout | Any failed page ends the run: `504` or `503` produce no match result. Fail closed: the match never reports "missing" or "matched" from a partial read. A hub with no report answers `422 CAPABILITY_NOT_SUPPORTED`; reconciliation then covers only orders `payments` knows, by status query. |
| Tenancy | The tenant comes from the token only; one report per tenant and day. `businessDate` in the future is `400`. |
| Size | At most 500 orders per page, 100 by default. At 10x the demo volume (100,000 orders in a day, SGD) a run is 200 pages; at about 50 ms a page that is about 10 s, and no transaction is open while it runs. |

**Simulator.** The simulator serves the report from its order log. Orders submitted through the ACL appear with `submissionSeen: true`. The new control call `injectHubOrder` (`POST /hub/v1/simulator/orders`) puts in an order the ACL never forwarded, settled at the hub, which is the demo "the simulator reports a payment settled that we show as unknown". A mismatched order is made with the existing scripts (`LOST_STATUS`): our side stays `UNKNOWN`, the hub says `ACSC`. Tests: matched, mismatched, missing, two pages with a settlement between them (same snapshot), an expired cursor, a future date, a foreign tenant's orders absent.

## 3. Decisions needed

1. **Snapshot lifetime (Luong, or Bảo for the bank's day end).** Recommended default 15 minutes, a profile setting, because a daily run is short and a longer snapshot holds more memory in the ACL. Confirm.
2. **Personal data on entries (An).** `counterpartyNameMasked`, `payerNote` and `description` are optional and marked personal data; An to confirm the 35-character cut and the strip rules in `core-acl`.
3. **Activity over several accounts (Mai or Luong, for #322).** One account at a time with an `accountId` parameter (recommended: no merged cursor to get wrong), or a fan-out in `payments`.
4. **Receipt of a core-only entry.** An entry with no `reference` matching an order has no receipt; the app hides the button. Not a contract change.

## 4. Follow-up for Hải (not in this pull request)

The core simulator entries and the hub simulator report, with the tests listed above, as the acceptance criteria of #349 and #351 state.
