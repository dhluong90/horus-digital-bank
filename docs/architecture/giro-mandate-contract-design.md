# Hub contract: GIRO mandates and eDDA events

_Author: Kiến (program architect). Date: 16 Dec 2026. Issue: #350 (blocks #313, #314, #341). Decisions: D-095 (scope), D-112 (limit capped at the organisation's request) and D-117 (no expiry on a mandate; a request lapses on the organisation's own date). Contracts: [`payment-hub-acl.yaml`](../../libs/adapter-sdk/api/payment-hub-acl.yaml) 1.1.0, [`events/payment-hub-acl.yaml`](../../libs/adapter-sdk/api/events/payment-hub-acl.yaml) 1.1.0, [`simulator-control.yaml`](../../adapters/payment-hub-acl/api/simulator-control.yaml) 1.1.0. Capability row 13 of [`acl-contracts.md`](../../libs/adapter-sdk/docs/acl-contracts.md). Builds on [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md): the channel stops at the bank's hub, and the hub, not the channel, decides whether a debit is allowed._

## 1. What is added

| Part | Content |
|---|---|
| Calls (additive, v1.1.0) | `GET /hub/v1/mandates` (list), `GET /hub/v1/mandates/{id}`, `POST .../{id}:approve`, `:set-limit`, `:reject`, `:cancel` |
| Events (additive, v1.1.0) | `payment-hub.mandate.requested.v1`, `payment-hub.mandate.changed.v1`, `payment-hub.debit.advised.v1`, keyed `tenantId:mandateId` |
| Terms on the mandate | `requestedLimit` (the organisation's maximum per collection, fixed by the request) and `perDebitLimit`, set by the customer on approve or `:set-limit`, never above `requestedLimit`. **No expiry: a mandate is valid until cancelled (D-117).** |
| Simulator control (v1.1.0) | `POST /hub/v1/simulator/mandate-requests`, `.../mandates/{id}:biller-cancel`, `.../debits` |

The hub owns the mandate. `payments` keeps a projection fed by the events and reads the hub after any gap. `payments` never decides whether a debit is allowed; it only shows the answer.

## 2. State machine

```mermaid
stateDiagram-v2
  [*] --> PENDING_APPROVAL: mandate.requested
  PENDING_APPROVAL --> ACTIVE: approve (limit)
  PENDING_APPROVAL --> REJECTED: reject
  PENDING_APPROVAL --> EXPIRED: requestExpiresAt passed
  ACTIVE --> ACTIVE: set-limit
  ACTIVE --> CANCELLED: cancel (customer), biller or bank
  REJECTED --> [*]
  CANCELLED --> [*]
  EXPIRED --> [*]
```

| From | Action | To | Same action again |
|---|---|---|---|
| PENDING_APPROVAL | approve | ACTIVE | ACTIVE with the same limit: `200` no-op; another limit: `409 MANDATE_STATE_CONFLICT` |
| PENDING_APPROVAL | reject | REJECTED | `200` no-op |
| ACTIVE | set-limit | ACTIVE, version up | the same limit: `200` no-op |
| ACTIVE | cancel | CANCELLED | `200` no-op |
| any other pair | | | `409 MANDATE_STATE_CONFLICT` (after the request lapsed: `422 MANDATE_REQUEST_EXPIRED` on approve) |

REJECTED, CANCELLED and EXPIRED are final. `EXPIRED` is only a request nobody answered by the organisation's own `requestExpiresAt`; an active mandate never expires. A new request is a new mandate with a new id.

## 3. Main flow: approve, then cancel, then a refused debit

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer (Satish)
  participant APP as App via payments-bff
  participant PAY as payments
  participant HA as payment-hub-acl
  participant HUB as Bank hub (simulated)
  HUB--)HA: eDDA request from Harbour Life, most SGD 500 per collection
  rect rgba(232, 245, 233, 0.6)
    Note over HA: TX inbox, mandate PENDING_APPROVAL, outbox
  end
  HA--)PAY: payment-hub.mandate.requested.v1
  PAY--)APP: notify the customer
  C->>APP: approve with limit SGD 300
  APP->>PAY: approve, step-up passed, key k1
  PAY->>HA: POST /hub/v1/mandates/MND-1:approve, key k1, customerId from the session
  HA-->>PAY: 200 ACTIVE, version 2
  HA--)PAY: payment-hub.mandate.changed.v1, ACTIVE, version 2
  Note over PAY: projection updated once, duplicate event dropped
  HUB--)HA: biller collects SGD 120
  HA--)PAY: payment-hub.debit.advised.v1, ACCEPTED
  C->>APP: lower the limit to SGD 200 (no step-up)
  APP->>PAY: set limit, key k3
  PAY->>HA: POST /hub/v1/mandates/MND-1:set-limit, key k3
  HA-->>PAY: 200 ACTIVE, version 3
  C->>APP: cancel the mandate
  APP->>PAY: cancel, key k2
  PAY->>HA: POST /hub/v1/mandates/MND-1:cancel, key k2
  alt answered
    HA-->>PAY: 200 CANCELLED, version 4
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
- **Limit.** A limit above `requestedLimit`, or in another currency, is `422 MANDATE_LIMIT_EXCEEDS_REQUEST`, on approve and on `:set-limit` alike (D-112). A lapsed request is `422 MANDATE_REQUEST_EXPIRED`. Without a `perDebitLimit` there is no approval: the schema requires it, so a mandate is never unlimited by default. Step-up is not the hub's call: `payments` applies it when the customer raises the limit, compares with the current limit before it calls (D-112: lowering needs none), and a timed-out `:set-limit` is read back; until the read shows the new limit the lower of the two limits is the one in force (fail closed).
- **Refused debit reasons.** `NO_MANDATE` (`MD01`, cancelled, expired, pending or rejected), `LIMIT_EXCEEDED` (`AM14`), `INSUFFICIENT_FUNDS` (`AM04`). `NO_MANDATE` is a value of the new `DebitReasonCode`, not of the shared `ReasonCode`: the contract gate counts a value added to a response enum as breaking, and the ignore files stay untouched.

## 5. Tenant and ownership

The tenant comes from the token only (AP-17); every row and key carries it. A mandate of another tenant, or of another customer, is `404 MANDATE_NOT_FOUND` on a read and `422 MANDATE_NOT_OWNED` on a write, so the API does not confirm that an id exists. `customerId` is always taken from the authenticated session by `payments`, never from the app. Events carry the biller's name (an organisation) and the bank's party id, no customer name or account holder name (AP-20).

## 6. Simulator behaviour for the demos

| Demo | Control call | Result |
|---|---|---|
| Approved | `raiseMandateRequest` (requested limit SGD 500), then `approve` with SGD 300 | event `requested`, then `ACTIVE`; `GET` lists it; a debit of SGD 120 is `ACCEPTED`, SGD 400 is `REFUSED LIMIT_EXCEEDED`; `:set-limit` SGD 600 is `422 MANDATE_LIMIT_EXCEEDS_REQUEST` |
| Rejected | `raiseMandateRequest`, then `reject` | `REJECTED`; a debit is `REFUSED NO_MANDATE` |
| Cancelled | approve, then `cancel` (or `biller-cancel`) | `CANCELLED`; the next debit is `REFUSED NO_MANDATE` |
| Request lapses | `requestTtlSeconds: 5`, no answer | `EXPIRED` event (the organisation's own expiry); an approve is `422 MANDATE_REQUEST_EXPIRED` |
| Funds short | core link on, balance below the debit | `REFUSED INSUFFICIENT_FUNDS` |

With the core link on, an accepted debit is booked once in the simulated core, keyed by `debitId`.

## 7. Tests for #313, #314 and the simulator

Approve, set-limit lower and above the request, reject, cancel, request lapse; debit within, above the limit, after cancel, under a request never approved; replay of each POST, key reuse mismatch, a stale event version dropped, a timeout read, another customer's mandate (`404` and `422`), another tenant's mandate (`404`).

## 8. Decisions needed

1. **Request lifetime (Bảo).** The simulator default is seven days and the profile can change it. The real eDDA window is the scheme's; Bảo to confirm.
2. **Biller-initiated change of the requested maximum.** Not in 1.1.0: an organisation that wants more collects a new request. Confirm.
3. **Frequency.** The mandate carries no frequency; the hub enforces the limit only. Add it later, as an optional field, if the product wants "monthly" shown.

D-117 settled the earlier question of a mandate expiry: there is none.

## 9. Follow-up for Hải (not in this pull request)

The `simulated` backend, the `HubController` and the `payments` side, as issue #350's acceptance criteria list. The contract is merged first so the simulator follows it.
