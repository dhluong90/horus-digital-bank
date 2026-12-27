# ADR-0009: One Payment Order for every payment method; variation by configuration and plug-ins

- Status: Accepted in principle (product owner, 9 Dec 2026, D-084); contract proposed by architecture in issue #279, pending the consumer review by the backend engineer. Refines ADR-0003 and ADR-0007, and builds on ADR-0008.
- Date: 2026-12-09
- Deciders: product owner (decides), architecture (proposes)
- Scope: `services/payments` (OpenAPI and AsyncAPI), `process/payment-process` (stage toggles), `profiles/` (bank profile schema), `tools/apply-profile.sh`
- Contract: [`services/payments/api/openapi.yaml`](../../services/payments/api/openapi.yaml) (`/api/v2/payment-orders`), [`services/payments/api/asyncapi.yaml`](../../services/payments/api/asyncapi.yaml) (`payments.order.*.v2`), [`profiles/schema/profile.schema.yaml`](../../profiles/schema/profile.schema.yaml)

## Context

On 9 Dec 2026 the product owner confirmed that the process, the API specification and the data object are the same for every payment method. A payment method may differ only in Rule Engine rule sets, bank profile configuration, or a separate plug-in component. He set the goal of completing every payment capability. This ADR is milestone 0: the contract that every later payment capability, and #274 (calling the core and hub ACLs), builds on.

The contract on `main` before this ADR did not match that rule or ADR-0008:

- `PaymentType` was a closed enum (`SG_FAST`, `SG_P2P`, ...). Adding a payment type needed a contract release, which contradicts ADR-0003 ("a payment type is a versioned configuration record").
- `PaymentOrderRequest` required an internal `creditorAccountId`. A PayNow proxy, an SGQR payload, a biller reference and an overseas beneficiary with an FX quote (D-078) had no standard shape.
- `OrderState` (`CREATED`, `RESERVED`, `COMPLETED`), `holdId` and `journalId` came from the ledger, which D-080 removed.
- `/api/v1/fast-participants` is scheme reference data, which belongs to the bank's payment hub (ADR-0008).
- `profiles/bank-a` still carried `rails`, `rail-fast`, the `ledger` block, the posting and core sync stages and `standInCob`, all stale after D-076 and D-080 to D-081.

## Decision

Every outbound payment is one Payment Order, created by one request (`POST /api/v2/payment-orders`) with a common core and a `creditor` chosen by `kind` (`ACCOUNT`, `PROXY`, `BILLER`, `OVERSEAS`). The payment type is a bank profile code that names its family, the creditor kinds it allows, its stages, its rule sets and the plug-in methods it uses. A new payment type is a profile change. A new way to resolve a creditor is a plug-in method behind a port in `payments`, and a change to the request or the process is never needed.

What this means in practice:

1. **Common core.** `paymentId`, `paymentType` (profile code), `partyId`, `debtorAccount`, `amount` (Money), `remittance`, `uetr`, `endToEndId`, `requestedExecutionDate`.
2. **Creditor by kind.** `oneOf` with discriminator `kind`. `ACCOUNT`: an account number, plus a bank code when the account is at another bank. `PROXY`: a profile `method` plus a proxy `value` (PayNow mobile, NRIC, UEN) or a `qrPayload` (SGQR), with the confirmed `proxyLookupId`. `BILLER`: biller code and bill reference. `OVERSEAS`: beneficiary, bank, country, route `PAYNOW_XB` or `SWIFT`, `fxQuoteRef`, purpose code and charge bearer (D-078). The contract fixes the kinds. Which kinds a type allows is configuration. Two server-side rules close the review of #280. (a) Name check: `POST /api/v1/proxy-lookups` takes a profile `method` plus a `value` or an SGQR `qrPayload`, decodes and resolves it, and returns the masked registered name and any QR-fixed amount or reference before confirmation; `resolveWith` is a map from the proxy type in the payload (MOBILE, UEN) to a method, and a QR-fixed amount or reference cannot be edited (`422 QR_AMOUNT_MISMATCH`, `QR_REFERENCE_MISMATCH`). A payload whose proxy type has no `resolveWith` entry answers `422 QR_PROXY_TYPE_UNSUPPORTED`; the lookup request is a `oneOf` of three shapes (by value, by QR payload, legacy record mode), and every proxy and QR code is listed in the operations' `x-horus-error-codes` (#290). A resolve-mode lookup returns an opaque `lookupId` and the masked name, never the creditor's account number or bank code; `payments` sets its id and expiry, binds it to the `partyId` and rate-limits lookups per party; the legacy record mode needs the scope `payments:proxy-record` and never satisfies `nameCheck: REQUIRED` (security review of #358). (b) First payment: `payeeId` sits once on the request for every creditor kind, and `payments` derives `firstPaymentToPayee` itself from the `customer` payee record; a client claim can never lower the step-up level. `:authorise` answers `409 CONTROL_OUTCOME_MISSING` unless every enabled control stage has a recorded outcome.
3. **Schedule.** The optional `schedule` makes the order recurring (`recurrence`) or links it to a standing instruction (`standingInstructionId`). A later `requestedExecutionDate` creates the order in `SCHEDULED`. Each type's profile entry says whether scheduling is allowed (`NONE`, `ONE_OFF`, `RECURRING`; default `NONE`).
4. **States.** The states are those of ADR-0008 plus the side states, as in the state table below. `holdReference` (from `core-acl`) and `limitReservationId` replace `holdId` and `journalId`. Hub facts sit in `submission` (state, service level, hub reference, hub status, `validUntil`).
5. **Events.** Lifecycle events are `payments.order.<event>.v2`, with one payload `OrderV2` that carries a creditor summary and no personal data. The one exception is `payments.order.authorised.v3`: `authorised.v2` already exists with the v1 payload, and AP-22 versions each event type on its own. v1 and v2 are published side by side on `payments.events.v1` with the same key until every consumer moves.
6. **Deprecation.** The v1 order operations, the v1 order events and `/api/v1/fast-participants` are deprecated with sunset 2027-03-31 (AP-05). Scheme participants come from the hub.
7. **Profile.** `paymentTypes.<code>` holds `family`, `serviceLevel`, `creditorKinds`, `methods`, `routes`, `nameCheck`, `fxQuote`, `schedule`, `disabledStages`, `ruleSets` and `limits`. `methods.<code>` is one plug-in instance: `plugin` (`PROXY_DIRECTORY`, `QR_DECODER`, `BILLER_DIRECTORY`, `FX_QUOTE_PROVIDER`) and `provider` (for example `hub` through `payment-hub-acl`, `sgqr`, `local`). `serviceLevels` replaces `rails`, and `holds`, `closeOfBusiness` and `hubSubmission` replace `ledger`. `tools/apply-profile.sh --check` rejects stale keys, unknown creditor kinds, undefined methods, a kind without the plug-in it needs, an undefined service level, a disabled mandatory stage, and a QR decoder whose `resolveWith` is missing or names a method that is not a `PROXY_DIRECTORY` with the same `proxyType` as its key (#290). The mandatory stages are now `pay-funds-reservation-v1` and `pay-hub-submit-v1`.

### Plug-in points

```mermaid
flowchart LR
  subgraph PP ["payment-process (one BPMN family: payment-order)"]
    ST["Stage subprocesses<br/>toggled per type"]
    RS["Rule sets per variation point<br/>default or per type"]
  end
  subgraph PAY ["payments (Payment Order v2)"]
    API["1. POST /api/v2/payment-orders<br/>one request, creditor by kind"]
    PRO["2. Profile resolver<br/>paymentTypes, methods"]
    subgraph SPI ["Plug-in ports (SPI)"]
      PD["PROXY_DIRECTORY"]
      QR["QR_DECODER"]
      BD["BILLER_DIRECTORY"]
      FX["FX_QUOTE_PROVIDER"]
    end
    ORD[("Order register<br/>states, submission, holdReference")]
  end
  HUB["payment-hub-acl<br/>/hub/v1"]
  LOC["Local directories<br/>in payments"]
  PROF["profiles/bank-a<br/>validated by apply-profile.sh"]
  PP -- "3. create, transitions" --> API
  API -- "4. type and method lookup" --> PRO
  PROF -. "5. applied by maker-checker" .-> PRO
  PRO -- "6. resolve creditor" --> PD
  PRO --> QR
  PRO --> BD
  PRO --> FX
  PD -- "7. provider hub" --> HUB
  FX -- "8. provider hub" --> HUB
  QR -- "9. provider sgqr" --> LOC
  BD -- "10. provider local" --> LOC
  API --> ORD
  PP -. "11. reads stage toggles and rule sets per type" .-> PRO

  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  class API,PRO,PD,QR,BD,FX host
  class ST,RS engine
  class ORD,PROF db
  class HUB,LOC external
```

### Payment Order v2 states

The main path and the hub-driven transitions are those of ADR-0008. This ADR places the side states on it. Screening is a control between `VALIDATED` and `AUTHORISED` (ADR-0008), so a screening review starts from `VALIDATED` and returns to it; the payment process design placed it on `INITIATED` before `VALIDATED` existed. `:verb` is the operation on `/api/v2/payment-orders/{paymentId}`; hub transitions come from `payment-hub-acl` events, or from the answers to `:submit-to-hub` and `:query-hub-status`.

| From | Trigger | To | Event |
|---|---|---|---|
| none | create, execution date today | `INITIATED` | `initiated.v2` |
| none | create, later execution date | `SCHEDULED` | `scheduled.v2` |
| `SCHEDULED` | `:activate` on the execution date | `INITIATED` | `initiated.v2` |
| `INITIATED` | `:validate` | `VALIDATED` | `validated.v2` |
| `INITIATED`, `VALIDATED` | `:reject` | `REJECTED` | `rejected.v2` |
| `VALIDATED` | `:hold-for-review` | `PENDING_REVIEW` | `screening-hold.v2` |
| `PENDING_REVIEW` | an approved release by two people (D-149); `:clear-review` answers `409` since #676 | `VALIDATED` | `screened.v2` |
| `VALIDATED` | `:block` | `BLOCKED` | `blocked.v2` |
| `PENDING_REVIEW` | an approved refusal by two people before the end of the hold (D-149); `:block` from its end on, `409` before it since #676 | `BLOCKED` | `blocked.v2` |
| `VALIDATED` | `:request-authorisation` | `PENDING_AUTH` | `pending-auth.v2` |
| `PENDING_AUTH` | `:sign` | `VALIDATED` | `signed.v2` |
| `PENDING_AUTH` | `:expire` | `EXPIRED` | `expired.v2` |
| `VALIDATED` | `:authorise` | `AUTHORISED` | `authorised.v3` |
| `AUTHORISED` | `:submit-to-hub`, hub `ACCP` or `PDNG` | `ROUTED` (`hubPending` on `PDNG`) | `routed.v2` (and `hub-pending.v2`) |
| `AUTHORISED` | `:submit-to-hub`, hub refuses | `FAILED` | `failed.v2` |
| `ROUTED` | hub `PDNG` / `ACCP` after `PDNG` | `ROUTED`, flag set / cleared | `hub-pending.v2` / `hub-resumed.v2` |
| `ROUTED`, `UNKNOWN` | hub `ACSP` | `SENT` | `sent.v2` |
| `UNKNOWN` | hub `ACCP` or `PDNG` | `ROUTED` | `routed.v2` |
| `ROUTED`, `SENT`, `UNKNOWN` | hub `ACSC` | `SETTLED` | `settled.v2` |
| `ROUTED`, `SENT`, `UNKNOWN` | hub `RJCT`, or final "not found" (D-083) | `FAILED` | `failed.v2` |
| `AUTHORISED` (unconfirmed), `ROUTED`, `SENT` | `:mark-status-unknown` (never while `hubPending`) | `UNKNOWN` | `status-unknown.v2` |
| `UNKNOWN` | `:resolve`, four-eyes, with hub evidence | `SETTLED` or `FAILED` | `settled.v2` or `failed.v2` |
| `SETTLED` | hub return or accepted recall | `RETURNED` | `returned.v2` |

```mermaid
stateDiagram-v2
  [*] --> INITIATED: created for today
  [*] --> SCHEDULED: created for a later date
  SCHEDULED --> INITIATED: execution date
  INITIATED --> VALIDATED: checks pass
  INITIATED --> REJECTED: check refuses
  VALIDATED --> REJECTED: control or limit refuses
  VALIDATED --> PENDING_REVIEW: possible screening hit
  PENDING_REVIEW --> VALIDATED: review cleared
  PENDING_REVIEW --> BLOCKED: true hit
  VALIDATED --> BLOCKED: kill switch or block
  VALIDATED --> PENDING_AUTH: step-up needed
  PENDING_AUTH --> VALIDATED: signed
  PENDING_AUTH --> EXPIRED: window passed
  VALIDATED --> AUTHORISED: controls pass
  AUTHORISED --> ROUTED: hub accepted or pending
  AUTHORISED --> FAILED: hub refused
  AUTHORISED --> UNKNOWN: submit unconfirmed, queries found nothing
  ROUTED --> ROUTED: PDNG sets hubPending, ACCP clears it
  ROUTED --> SENT: hub in settlement
  ROUTED --> SETTLED: hub settled
  SENT --> SETTLED: hub settled
  ROUTED --> FAILED: hub rejected
  SENT --> FAILED: hub rejected
  ROUTED --> UNKNOWN: no answer
  SENT --> UNKNOWN: no answer
  UNKNOWN --> ROUTED: hub accepted or pending
  UNKNOWN --> SENT: hub in settlement
  UNKNOWN --> SETTLED: hub settled or four-eyes repair
  UNKNOWN --> FAILED: rejected, final not found or four-eyes repair
  SETTLED --> RETURNED: return or recall
  REJECTED --> [*]
  BLOCKED --> [*]
  EXPIRED --> [*]
  FAILED --> [*]
  SETTLED --> [*]
  RETURNED --> [*]
```

## Options considered

1. **One request with a creditor `oneOf` by kind; types and methods in the profile (chosen).**
   - Pros: one data object and one state machine for every method, as the product owner decided. A new type such as FAST to account, or a new market's proxy scheme, is a profile entry plus, at most, a plug-in method. Generated clients get a discriminated union, so the BFF and the PWA switch on `kind` and never on the payment type. Validation stays in `payments` against the profile.
   - Cons: the profile becomes a real contract and needs its own schema and check (added here). A `oneOf` asks more of code generators than a flat object. Payment type codes are strings, so a typo shows up as `422 PAYMENT_TYPE_UNKNOWN` at run time instead of a compile error.
   - Cost: a v2 path beside v1, a profile schema, and a run of the check in `apply-profile.sh`.
2. **One endpoint per method (`/proxy-payments`, `/bill-payments`, `/overseas-payments`).**
   - Pros: each request is small and easy to read, and needs no `oneOf`.
   - Cons: it contradicts the decision directly. The process and the BFF branch on the endpoint, the common core is copied into each request and drifts, and every new method is a contract release.
3. **A flat request with every optional field (`creditorAccountId`, `proxyValue`, `billerCode`, `iban`, ...) plus a closed `PaymentType` enum.**
   - Pros: the smallest change from v1, and code generators find it trivial.
   - Cons: the schema cannot say which fields belong together, so rules hide in code. Adding a type means adding an enum value, which is a contract change. Personal data fields sit beside routing fields with no structure.
4. **Evolve `/api/v1` in place.**
   - Pros: no second path.
   - Cons: the state renames, the move away from the type enum and the required `creditor` are breaking under AP-05, and oasdiff (CT-02) refuses them inside a major version. AP-04 requires `/v2`.

## Consequences

- **Easier**
  - Completing the payment capabilities becomes mostly configuration and plug-ins: FAST to account, PayNow, SGQR, bills, PayNow cross-border and SWIFT all use one request and one state machine.
  - #274 implements one order model against the ACLs, not one per method.
  - `apply-profile.sh` catches a type that allows a kind without the plug-in it needs before the profile is applied.
- **Harder**
  - Until the sunset, `payments` serves v1 and v2 and publishes both event families. v1 orders read through v2 with mapped states (`CREATED` and `RESERVED` read as `INITIATED` and `AUTHORISED`, `COMPLETED` as `SETTLED`).
  - Consumers must handle a discriminated union and treat unknown enum values as "other" (AP-05 tolerant reader).
  - `authorised.v3` stands next to the v2 family. The reason is written in the AsyncAPI file and in this ADR, so nobody "fixes" it later.
- **Obligations**
  - Backend engineer: consumer review of the contract (issue #279), then implement v2 in `payments` and move `payment-process` to it in #274 or a follow-up issue. Seed data and the demo script switch to the v2 request.
  - Architecture: the standing instruction resource (create, pause, cancel, list occurrences) and the cancel transition for `SCHEDULED` orders are the next contract slice. Neither is in this ADR.
  - Product manager: map each payment capability in the plan onto a profile type and the plug-ins it needs.

## Open questions

- **Cancelling a scheduled order.** ADR-0008 has no `CANCELLED` state. Architecture proposes one with the standing instruction slice (a customer cancel is not a rejection). It is not a product owner decision unless the customer journey changes.
