# Firm FX quotes, tracking and the movable simulator clock

_Author: Kiến (program architect). Date: 16 Dec 2026. Issues: #352 (blocks #337, M6) and #353 (blocks #337, M6). Contracts: [`payment-hub-acl.yaml`](../../libs/adapter-sdk/api/payment-hub-acl.yaml) 1.3.0, [`events/payment-hub-acl.yaml`](../../libs/adapter-sdk/api/events/payment-hub-acl.yaml) 1.3.0, hub [`simulator-control.yaml`](../../adapters/payment-hub-acl/api/simulator-control.yaml) 1.4.0, core [`simulator-control.yaml`](../../adapters/core-acl/api/simulator-control.yaml) 1.2.0. All changes are additive (minor)._

## 1. #352: a firm quote before an overseas payment

`POST /hub/v1/fx-quotes` takes the service level (`SWIFT` or `XB_PAYNOW`), the amount the beneficiary is to receive and the currency of the account to debit. It answers a quote id, the rate as a decimal string, the converted amount, the validity (`quotedAt`, `expiresAt`) and the rate again as the bank shows it (`displayRate`) and one fee option per charge bearer (`OUR`, `SHA`, `BEN`), each with the total to debit. It is a query: no idempotency key, `Cache-Control: no-store`, scope `read`.

The submission names the quote in `fxQuoteId` and the bearer in `creditor.chargeBearer` (`DEBT` is `OUR`, `SHAR` is `SHA`, `CRED` is `BEN`). The hub refuses the order before it exists when the quote is unknown, lapsed or taken for another amount or service level. These are **problem codes** (`FX_QUOTE_UNKNOWN`, `FX_QUOTE_EXPIRED`, `FX_QUOTE_MISMATCH`, and `FX_PAIR_NOT_SUPPORTED` on the quote call), not new `ReasonCode` values: a new value of a response enum breaks a client that switches on it, and the contract is additive. A refused order is final (`REJECTED`); the customer asks for a new quote and pays with a new payment id.

Decisions D-131 to D-138 shape the contract as follows.

| Decision | In the contract |
|---|---|
| D-133 hold per route | The life of a quote is a tenant setting per service level: 60 seconds for `XB_PAYNOW`, 120 for `SWIFT`, 180 at most (a larger value is refused at startup). The server decides expiry; `expiresAt` is the truth and a countdown is display only. |
| D-134 fees are tenant configuration | The fee table carries an effective date and may differ per tenant (`acl.payment-hub.simulated.fx.tenants.<tenant>`). The simulator's figures (SWIFT 35.00, 15.00, 0.00; PayNow 0.50) are placeholders for a demo and not a price list; the real amounts are Luong's decision and are not in any seed. |
| D-135 "about" for BEN | `FxFeeOption.estimate` is true for `BEN`, where the intermediary fees are not known exactly; `OUR` is fixed. `XB_PAYNOW` offers one option (`SHA`). |
| D-132 corridor cap | Over the cap the hub answers `422 CORRIDOR_CAP_EXCEEDED` on the quote call. It is a refusal: no splitting. The cap itself, what was sent today and the "send by bank transfer" link belong to the profile in `payments`. The simulator's default is SGD 1,000.00 per payment on `XB_PAYNOW`. |
| D-131 purpose per corridor | `purposeCode` stays optional on the submission. Whether a corridor asks is its profile in `payments`. |
| D-136 recipient identifier per corridor | No contract change: the proxy types (`MOBILE`, `NRIC`, `UEN`, `VPA`, `FOREIGN_MOBILE`) exist, and a further type (a national ID for DuitNow or PromptPay) is an additive change when that corridor is built. The simulator seeds a UPI address and Malaysian and Thai mobile numbers, all synthetic. |
| D-137 at most four steps, no compliance step | `sequence` is 1 to 4. The ACL drops a hub step on its hidden list (`acl.payment-hub.tracking-hidden-steps`, default `ON_HOLD`, `SCREENING`, `COMPLIANCE_HOLD`, `AML_REVIEW`, `SANCTIONS_HOLD`) and any step past the fourth, before the inbox: no event, and the status query never shows one. The words the customer sees are a table in `payments`. |
| D-138 rate direction | `displayRate` gives the pair the way the bank quotes it ("1 US$ = S$1.3412" or "S$1 = Rs 62.1118"), set per pair (`Rate.displayBase`). It is display only; amounts come from `rate`. |

Rounding is `HALF_UP` to the minor unit of the debit currency, once, on the converted amount; fees are whole minor units. Money is never a float: the rate is a string.

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer
  participant PAY as payments
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  participant CA as core-acl
  C->>PAY: pay USD 1,000.00 from an SGD account
  PAY->>HA: POST /hub/v1/fx-quotes
  HA->>HUB: quote(SWIFT, USD 1000.00, SGD)
  HUB-->>HA: rate, converted, fee options, expiresAt
  HA-->>PAY: quote
  PAY-->>C: show rate, fee options, countdown
  C->>PAY: confirm with a fee option
  PAY->>HA: POST /hub/v1/payment-orders (fxQuoteId, chargeBearer)
  HA->>HUB: submit with quote
  alt quote firm and matching
    HUB-->>HA: ACTC
    HA->>CA: hold the quote total in SGD
    HA-->>PAY: 202 acknowledged
  else unknown, lapsed or mismatched
    HUB-->>HA: refusal
    HA-->>PAY: 422 FX_QUOTE_*
  end
  Note over HA,HUB: no database transaction is open during any hub call
```

## 2. #353: tracking and a clock you can move

An overseas payment is tracked after the hub accepts it for settlement. Each step is one event `payment-hub.payment.tracked.v1` (key `tenantId:paymentId`, step open and extensible: `SENT`, `AT_INTERMEDIARY`, `CREDITED`, a bank, a sequence and the time of the step), deduplicated by the hub message id like every push. The status query returns the last step in `lastTrackingStep`, so a caller that missed an event reads it. Tracking is a view: it never changes the payment status.

The simulator's clock is **the service's, not the tenant's**: one forward-only offset on the system clock, moved by `POST /hub/v1/simulator/clock:advance` (1 second to 31 days). The hub first moves the linked core's clock (`POST /core/v1/simulator/clock:advance`), so if the core is unreachable nothing moves and the answer is `503`; it then moves its own and runs every step that fell due, in order of due time. Quote life, report snapshot life and tracking steps all follow this clock, so a demo moves a day in a call and a test needs no sleeping. The control exists only under the `simulator` profile with `control-enabled` on.

```mermaid
sequenceDiagram
  autonumber
  actor D as Demo or test
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  participant CA as core-acl
  D->>HA: POST /hub/v1/simulator/clock:advance (1 day)
  HA->>HUB: advance
  HUB->>CA: POST /core/v1/simulator/clock:advance
  CA-->>HUB: core clock moved
  Note over HUB: the clock moves only after the core did
  HUB->>HUB: run due steps in due order
  HUB-->>HA: push AT_INTERMEDIARY
  rect rgb(232, 245, 233)
    Note over HA: one short transaction: dedupe by hub message id, outbox row
    HA->>HA: record, publish payment.tracked.v1
  end
  HA-->>D: now, businessDate, stepsRun
```

## 3. Numbers and limits

| Concern | Figure |
|---|---|
| Open quotes | Held in memory per tenant (the quote life is at most 180 seconds, so lapsed quotes are few); lapsed ones are dropped an hour after expiry; at most 10,000 open per tenant, then `503`. At 200 bytes each that is 2 MB. |
| Quote call | One hub call, no database; budget 1 s; the ACL does not retry it. |
| Tracking steps | Three per overseas order; a day's 5,000 overseas orders queue 15,000 tasks in a heap, under 2 MB. |
| Report snapshots | Cap of 2 per tenant and business date; lifetime default 15 minutes, 1 to 30; a snapshot of 5,000 orders is about 1 MB. |

## 4. Decisions needed

The fee amounts remain Luong's decision (D-134); nothing here sets them. Rate and fee tables, the quote life, the cap, the tracking steps and the snapshot lifetime are properties with the defaults above.

**First item for the M5 build (not in this change).** The Keycloak realm has only `payments-operator`. D-124 (claim by makers only, checkers read and release a lapsed lease) and D-128 (a viewer exports masked evidence, unmasked needs a checker) need roles `payments-maker`, `payments-checker`, `payments-viewer` with scopes for claim, approve and export, **enforced in the `payments` API on the server**. They belong to the `payments` OpenAPI and the realm export, which this change does not touch; the hub contract here has no user roles, only the service scopes `read`, `write` and `simulate`.
