# Hub contract: GIRO mandates and eDDA events

_Author: Kiến (program architect). Date: 16 Dec 2026. Issue: #350 (blocks #313, #314, #341). Decision: D-095. Contracts: [`payment-hub-acl.yaml`](../../libs/adapter-sdk/api/payment-hub-acl.yaml) 1.1.0, [`events/payment-hub-acl.yaml`](../../libs/adapter-sdk/api/events/payment-hub-acl.yaml) 1.1.0, [`simulator-control.yaml`](../../adapters/payment-hub-acl/api/simulator-control.yaml) 1.1.0. Capability row 13 of [`acl-contracts.md`](../../libs/adapter-sdk/docs/acl-contracts.md). Builds on [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md): the channel stops at the bank's hub, and the hub, not the channel, decides whether a debit is allowed._

## 1. What is added

| Part | Content |
|---|---|
| Calls (additive, v1.1.0) | `GET /hub/v1/mandates` (list), `GET /hub/v1/mandates/{id}`, `POST .../{id}:approve`, `:reject`, `:cancel` |
| Events (additive, v1.1.0) | `payment-hub.mandate.requested.v1`, `payment-hub.mandate.changed.v1`, `payment-hub.debit.advised.v1`, keyed `tenantId:mandateId` |
| Terms on the mandate | `perDebitLimit` (Money) and `expiresOn`, set by the customer on approve and never above what the biller proposed |
| Simulator control (v1.1.0) | `POST /hub/v1/simulator/mandate-requests`, `.../mandates/{id}:biller-cancel`, `.../debits` |

The hub owns the mandate. `payments` keeps a projection fed by the events and reads the hub after any gap. `payments` never decides whether a debit is allowed; it only shows the answer.

## 2. State machine

```mermaid
stateDiagram-v2
  [*] --> PENDING_APPROVAL: mandate.requested
  PENDING_APPROVAL --> ACTIVE: approve (limit, expiry)
  PENDING_APPROVAL --> REJECTED: reject
  PENDING_APPROVAL --> EXPIRED: requestExpiresAt passed
  ACTIVE --> CANCELLED: cancel (customer), biller or bank
  ACTIVE --> EXPIRED: expiresOn passed
  REJECTED --> [*]
  CANCELLED --> [*]
  EXPIRED --> [*]
```

| From | Action | To | Same action again |
|---|---|---|---|
| PENDING_APPROVAL | approve | ACTIVE | ACTIVE with the same terms: `200` no-op; other terms: `409 MANDATE_STATE_CONFLICT` |
| PENDING_APPROVAL | reject | REJECTED | `200` no-op |
| ACTIVE | cancel | CANCELLED | `200` no-op |
| any other pair | | | `409 MANDATE_STATE_CONFLICT` (after the request lapsed: `422 MANDATE_REQUEST_EXPIRED` on approve) |

REJECTED, CANCELLED and EXPIRED are final. A new request is a new mandate with a new id.

## 3. Main flow: approve, then cancel, then a refused debit

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer (Satish)
  participant APP as App via payments-bff
  participant PAY as payments
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  HUB--)HA: eDDA request from Harbour Life, SGD 500 proposed
  rect rgba(232, 245, 233, 0.6)
    Note over HA: TX inbox, mandate PENDING_APPROVAL, outbox
  end
  HA--)PAY: payment-hub.mandate.requested.v1
  PAY--)APP: notify the customer
  C->>APP: approve with limit SGD 300
  APP->>PAY: POST mandates approve, step-up passed, key k1
  PAY->>HA: POST /hub/v1/mandates/MND-1:approve, key k1, customerId from the session
  HA-->>PAY: 200 ACTIVE, version 2
  HA--)PAY: payment-hub.mandate.changed.v1, ACTIVE, version 2
  Note over PAY: projection updated once, duplicate event dropped
  HUB--)HA: biller collects SGD 120
  HA--)PAY: payment-hub.debit.advised.v1, ACCEPTED
  C->>APP: cancel the mandate
  APP->>PAY: cancel, key k2
  PAY->>HA: POST /hub/v1/mandates/MND-1:cancel, key k2
  alt answered
    HA-->>PAY: 200 CANCELLED, version 3
  else 504 HUB_TIMEOUT
    HA-->>PAY: 504, outcome unknown
    PAY->>HA: GET /hub/v1/mandates/MND-1 until CANCELLED, then repeat the same key
  end
  HUB--)HA: biller collects SGD 120 again
  HA--)PAY: payment-hub.debit.advised.v1, REFUSED NO_MANDATE (MD01)
```

The ACL's own transaction covers only its database (inbox row, mandate row, outbox row). The call to the hub is outside it (T-07).

## 4. Idempotency, errors and fail-closed

- **Keys.** Every POST needs `Idempotency-Key`: the customer action's key (AP-08), forwarded by `payments`. Same key and body returns the first answer with `Idempotency-Replayed: true`; same key, other body is `422 IDEMPOTENCY_KEY_REUSE_MISMATCH`; still running is `409 IDEMPOTENCY_IN_FLIGHT`. Business replays (second approve with a new key) are the no-ops of section 2.
- **Events.** At least once. Consumers deduplicate on the CloudEvents `id` and on `version`: an event with a version not above the held one is dropped. `debit.advised` is emitted once per `debitId`.
- **Timeout (`504 HUB_TIMEOUT`).** The outcome is unknown. The caller reads `getMandate` before any retry. **Fail closed for money:** an approve that timed out is not shown or used as active until the hub says `ACTIVE`; a cancel that timed out is shown as "cancelling", never as "active", and is retried with the same key. The hub, not the channel, refuses a debit, so a cancel that is late cannot be made worse by the channel.
- **No hub, nothing sent.** `503 HUB_UNAVAILABLE` leaves the mandate unchanged and may be retried with the same key.
- **Terms.** A limit or expiry above the proposal, or another currency, is `422 MANDATE_TERMS_EXCEED_REQUEST`. A lapsed request is `422 MANDATE_REQUEST_EXPIRED`. Without a `perDebitLimit` there is no approval: the schema requires it, so a mandate is never unlimited by default.
- **Refused debit reasons.** `NO_MANDATE` (`MD01`, cancelled, expired, pending or rejected), `LIMIT_EXCEEDED` (`AM14`), `INSUFFICIENT_FUNDS` (`AM04`). `NO_MANDATE` is a value of the new `DebitReasonCode`, not of the shared `ReasonCode`: the contract gate counts a value added to a response enum as breaking, and the ignore files stay untouched.

## 5. Tenant and ownership

The tenant comes from the token only (AP-17); every row and key carries it. A mandate of another tenant, or of another customer, is `404 MANDATE_NOT_FOUND` on a read and `422 MANDATE_NOT_OWNED` on a write, so the API does not confirm that an id exists. `customerId` is always taken from the authenticated session by `payments`, never from the app. Events carry the biller's name (an organisation) and the bank's party id, no customer name or account holder name (AP-20).

## 6. Simulator behaviour for the demos

| Demo | Control call | Result |
|---|---|---|
| Approved | `raiseMandateRequest`, then `approve` with SGD 300 | event `requested`, then `ACTIVE`; `GET` lists it; a debit of SGD 120 is `ACCEPTED`, SGD 400 is `REFUSED LIMIT_EXCEEDED` |
| Rejected | `raiseMandateRequest`, then `reject` | `REJECTED`; a debit is `REFUSED NO_MANDATE` |
| Cancelled | approve, then `cancel` (or `biller-cancel`) | `CANCELLED`; the next debit is `REFUSED NO_MANDATE` |
| Request lapses | `requestTtlSeconds: 5`, no answer | `EXPIRED` event; an approve is `422 MANDATE_REQUEST_EXPIRED` |
| Funds short | core link on, balance below the debit | `REFUSED INSUFFICIENT_FUNDS` |

With the core link on, an accepted debit is booked once in the simulated core, keyed by `debitId`.

## 7. Tests for #313, #314 and the simulator

Approve, reject, cancel, expire; debit within, above the limit, after cancel, after expiry; replay of each POST, key reuse mismatch, a stale event version dropped, a timeout read, another customer's mandate (`404` and `422`), another tenant's mandate (`404`).

## 8. Decisions needed

1. **Request lifetime (Bảo).** The simulator default is seven days and the profile can change it. The real eDDA window is the scheme's; Bảo to confirm.
2. **Biller-initiated change of terms.** Not in 1.1.0: a biller who wants a higher limit sends a new request. Confirm.
3. **Frequency.** The mandate carries no frequency; the hub enforces limit and expiry only. Add it later, as an optional field, if the product wants "monthly" shown.

## 9. Follow-up for Hải (not in this pull request)

The `simulated` backend, the `HubController` and the `payments` side, as issue #350's acceptance criteria list. The contract is merged first so the simulator follows it.
