# Core lien contract: place, release, list, and the compliance lien

_Author: Kiến (program architect). Date: 16 Dec 2026. Issue: #347 (contract merged in #467; this note adds `core-acl` 1.3.0). Contract: [`core-acl.yaml`](../../libs/adapter-sdk/api/core-acl.yaml). Capability row 8 of [`acl-contracts.md`](../../libs/adapter-sdk/docs/acl-contracts.md). Builds on [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md) and [ADR-0012](../adr/0012-ongoing-customer-rescreening.md) decision 12 (inbound credits)._

## 1. What 1.3.0 adds

`#467` gave place, release and list with the release restriction (`STEP_UP`, `BRANCH`, `CORE_OPERATOR`) and `CORE_FUNDS_LOCKED`. Reading it against ADR-0012 found two things that would stop the bank enforcing the "accepted and held" rule for a restricted party's inbound credit:

| Finding | Evidence | Change in 1.3.0 |
|---|---|---|
| The simulated core refuses a lien on any account that is not `ACTIVE` or that carries a debit block. A restricted party's account has exactly that, so the compliance lien could never be placed. | `SimulatedCore.placeLien`, the `CORE_ACCOUNT_RESTRICTED` branch | A lien moves no money, so only a `CLOSED` account is refused. Text only; no schema change. |
| Nothing stops a compliance lien being tied to `STEP_UP`, which the customer satisfies with their own authenticator, or to a timer. | `ReleaseRestriction` enum, `expiresAt` | `reason: COMPLIANCE` requires `releaseRestriction: CORE_OPERATOR` (the bank's own control) and no `expiresAt`; any other pairing is `422 VALIDATION_FAILED`. |

Both changes are rules on existing fields; no schema change. Existing callers send `MONEY_LOCK` with `STEP_UP` and are unaffected. **A new enum value `COMPLIANCE_REVIEW` was tried first and dropped**: the contract gate (`oasdiff`, `response-property-enum-value-added`) counts a value added to a response enum as breaking, so it would need a 2.0 contract or an ignore entry. `CORE_OPERATOR` is the existing value that means the bank's operator, not the customer.

## 2. Main flow: inbound credit of a restricted party

```mermaid
sequenceDiagram
  autonumber
  participant HA as payment-hub-acl
  participant PAY as payments
  participant CUS as customer
  participant CA as core-acl
  participant CORE as Core (simulated)
  HA--)PAY: payment-hub.credit.received.v1 (accountId, amount)
  PAY->>CUS: eligibility of the account holder
  CUS-->>PAY: restricted (ADR-0012 facts)
  rect rgba(232, 245, 233, 0.6)
    Note over PAY: TX1 lien intent row, key = credit hubMessageId, outbox audit event
  end
  PAY->>CA: POST /core/v1/liens, key lck-{hubMessageId}, reason COMPLIANCE, CORE_OPERATOR, no expiry
  alt funds still there
    CA->>CORE: place lien
    CORE-->>CA: LIN-000001, availableBalance reduced
    CA-->>PAY: 201 CoreLien
  else credit already spent
    CA-->>PAY: 422 CORE_INSUFFICIENT_FUNDS
    Note over PAY: no retry, compliance work item
  else no answer
    CA-->>PAY: 504 CORE_TIMEOUT
    PAY->>CA: GET /core/v1/liens?reference=lck-{hubMessageId}
    Note over PAY: found: adopt it. Not found: repair queue, never a blind second place
  end
  rect rgba(232, 245, 233, 0.6)
    Note over PAY: TX2 store lienId, audit event
  end
  Note over PAY,CA: Later, after a LIFT approved under maker-checker (ADR-0012)
  PAY->>CA: POST /core/v1/liens/{lienId}:release, key rel-{lienId}, satisfiedRestriction CORE_OPERATOR
  CA-->>PAY: 200 released
```

No call to the core is made inside TX1 or TX2 (T-07). The placing code lives in `payments`; `customer` never calls the core.

## 3. Idempotency, errors and fail-closed

- **Keys.** Every POST needs `Idempotency-Key`. Place: a key derived from the cause, never a random one per attempt (`lck-{hubMessageId}` for a compliance lien, the lock id for Money Lock). Release: `rel-{lienId}`. A replay returns `200` with `Idempotency-Replayed: true`; the same key with a different body is `422 IDEMPOTENCY_KEY_REUSE_MISMATCH`; the key still running is `409 IDEMPOTENCY_IN_FLIGHT`.
- **Second route to the same lien.** `reference` is the caller's lock id and `listCoreLiens` finds the lien by it. After a `504` the caller lists by reference before any retry, as for holds.
- **Timeout.** `504 CORE_TIMEOUT` means the outcome is unknown. For a place it is treated as "possibly locked" and resolved by the list query; for a release as "still locked". Money Lock never tells the customer "unlocked" until a `200` or a list shows `RELEASED`.
- **Fail closed.** Any unrecognised restriction value, unmet restriction (`422 CORE_LIEN_RESTRICTION_NOT_MET`) or release of an expired lien (`409`) leaves the funds locked. A core that is down never frees a lien; it answers `503`.
- **Ordering rule that closes a gap.** The core refuses a debit that would cut into locked funds (`CORE_FUNDS_LOCKED`), so a held credit stays held even if a payment is submitted against it.

## 4. Tenant scoping and no tipping-off

The tenant comes from the token only (AP-17). A lien id of another tenant is `404 CORE_LIEN_NOT_FOUND`, never `403`. Release and list need the `svc:core-acl.write` and `.read` scopes of `payments`, the only caller (D-080).

A compliance lien must not tip off the customer or the sender. `payments` filters liens whose `reason` is `COMPLIANCE`, and the `LIEN_PRESENT` restriction they cause, out of every customer-facing answer; the BFF test in ADR-0012 decision 12 covers the words `LIEN` and `COMPLIANCE` as well. Residual, for Bảo: the customer can still see an available balance lower than the balance. The bank's channel shows `availableBalance` as "available"; whether to show the credit as pending instead is a domain call.

## 5. Simulator behaviour for the demos

| Demo | What the simulated core does |
|---|---|
| Place SGD 5,000 on an account with SGD 3,000 (insufficient funds) | `422 CORE_INSUFFICIENT_FUNDS`, nothing placed, no lien listed. Already in `#467`. |
| Place SGD 5,000 on a funded account | `201`, `availableBalance` falls by SGD 5,000, the account lists the lien apart from holds, `LIEN_PRESENT` is set. Already in `#467`. |
| Release without the restriction | `422 CORE_LIEN_RESTRICTION_NOT_MET`, lien stays. Already in `#467`. |
| Compliance lien on a restricted account (seed `100-300004-9`, status `RESTRICTED`) | `201`. **Change needed** (see section 7). |
| `COMPLIANCE` with `STEP_UP`, or with `expiresAt` | `422 VALIDATION_FAILED`. **Change needed.** |

## 6. Decisions needed

1. **Lien on a restricted account (Luong).** Recommended: accept it, refuse only `CLOSED`. The alternative, accept it only for `reason: COMPLIANCE`, makes the core interpret the reason for a second rule.
2. **Compliance lien and the visible balance (Bảo).** Lock-out invisible to the customer (available balance falls with no notice) or show the credit as pending. This design only guarantees that no code or reason reaches the customer.

## 7. Follow-up for Hải (not in this pull request)

`core-acl` simulator and tests: relax the account-status check in `placeLien` to `CLOSED` only, enforce the `COMPLIANCE` pairing, and add the tests of section 5. The contract is merged first so the simulator follows it, as the contract-first rule requires.
