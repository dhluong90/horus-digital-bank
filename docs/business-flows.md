# MVP business flows: three Singapore payments on one process

_Status: draft for review, 26 Nov 2026. Scope per the product owner's decisions D-004, D-008, D-009 and D-011: internal funds transfer (POC), proxy payment via PayNow over FAST, and bill payment added by configuration; one `payment-order` definition (D-036); a licensed bank on its own core (model E) with a mock core, mock FAST, mock PayNow directory and mock biller registry; PWA customer channel and a back-office channel (maker-checker in the Horus cockpit). Builds on [payments-singapore.md](architecture/payments-singapore.md), [ADR-0003](adr/0003-configurable-payment-process.md) and [ADR-0004](adr/0004-sub-ledger-and-core-adapter.md). Amounts are SGD in minor units (`50000` = SGD 500.00). Facts from memory are marked [VERIFY]; [A] is an assumption._

> **Superseded in part (8 and 9 Dec 2026).** ADR-0008 hands execution to the bank's payment hub, and D-080 drops the Ledger: the Ledger lanes and posting tables below describe the 26 Nov 2026 design. The current flows (hub hand-off, reject and compensation, UNKNOWN, optional channel hold through `core-acl`) are in the [payment flow design](architecture/payment-flow-design.md).


All commands are asynchronous (202 plus a status resource, outcome pushed to the PWA); login and step-up are the only synchronous steps. The process talks to the Ledger only; the Ledger reaches the core through its adapter (ADR-0004).

## 1. Use cases

### 1.1 Internal Funds Transfer (own accounts), SGD 200.00

**Customer journey (Satish Kumar, PWA).** 1. Open the app, sign in with password and passkey. 2. Home shows Everyday SGD 5,000.00 and Savings SGD 10,000.00. 3. Tap Transfer, choose From Everyday, To Savings (own accounts are listed, no payee setup). 4. Enter 200.00, optional note. 5. Review screen: from, to, amount, fee SGD 0.00, "Today, instant". 6. Confirm; no extra challenge because both accounts are his. 7. Spinner for about a second, then the receipt: reference, time, new balances. 8. Receipt is in History; no alert is sent for own-account moves [A].

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer (PWA)
  participant CH as Channel BFF
  participant PO as payment-order process
  participant RE as Rule Engine
  participant LED as Ledger (sub-ledger)
  participant CORE as Core (mock, via adapter)
  C->>CH: Confirm SGD 200.00 Everyday to Savings
  CH->>PO: start order, Idempotency-Key
  CH-->>C: 202 Accepted, status link
  PO->>RE: validate, screen, limits, step-up, route
  RE-->>PO: own account, screening skipped, no step-up, route CORE_INTERNAL
  rect rgb(232,245,233)
  Note over PO,LED: TX1 claim, call outside any DB transaction, TX2 record
  PO->>LED: reserve 20000, key
  LED->>CORE: placeHold 20000
  alt Insufficient funds or restriction
    CORE-->>LED: rejected
    LED-->>PO: not reserved
    PO-->>CH: REJECTED INSUFFICIENT_FUNDS, no hold, no posting
  else Core timeout or down at reserve
    LED-->>PO: not reserved (stand-in limit 0)
    PO-->>CH: REJECTED CORE_UNAVAILABLE, nothing to undo
  else Hold placed
    CORE-->>LED: hold ref
  end
  end
  rect rgb(255,248,225)
  PO->>LED: capture hold, same key
  LED->>CORE: postTransfer Dr Everyday, Cr Savings, hold ref
  CORE-->>LED: core journal id
  end
  PO-->>CH: COMPLETED event
  CH-->>C: Receipt, balances refreshed
```

Posting (happy path, one core journal, mirrored in the Ledger):

| Dr | Cr | Amount | Note |
|---|---|---|---|
| L-2020 Satish Everyday (100-200001-1) | L-2020 Satish Savings (100-200002-9) | 20000 | Hold of 20000 consumed in the same posting; no rail, no suspense, no GL batch |

### 1.2 Proxy Payment via PayNow to a mobile number, SGD 500.00

**Customer journey (Satish).** 1. Sign in. 2. Tap Pay, then PayNow. 3. Pick the saved payee "Ben Lim" (+65 9123 4567) or type a new mobile number. 4. Enter 500.00 and a note. 5. App looks up the proxy and shows the registered name, masked: "BEN L**" (EUPG payee confirmation). 6. Review: amount, fee SGD 0.00, "Instant via FAST". 7. Confirm (saved payee under SGD 1,000: no step-up). 8. Receipt "Sent", with an SMS or push alert; a rejected payment shows the reason and "your money was not moved".

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer (PWA)
  participant CH as Channel BFF
  participant PO as payment-order process
  participant RE as Rule Engine
  participant LED as Ledger (sub-ledger)
  participant CORE as Core (mock)
  participant RAIL as Mock PayNow directory and FAST
  C->>CH: Enter +65 9123 4567, SGD 500.00
  CH->>PO: start order (type PAYNOW_PROXY)
  CH-->>C: 202 Accepted
  PO->>RAIL: proxy lookup
  alt Proxy not found
    RAIL-->>PO: no record
    PO-->>CH: REJECTED PROXY_NOT_FOUND, no hold
  else Found, masked name
    RAIL-->>PO: BEN L**, bank code, account
  end
  PO->>RE: screening, limits, step-up, rail, fee
  RE-->>PO: allow, no step-up, rail FAST, fee 0
  PO->>LED: reserve 50000
  LED->>CORE: placeHold 50000
  CORE-->>LED: hold ref
  PO->>RAIL: pacs.008 out, wait for pacs.002
  alt FAST rejects (injected fault)
    RAIL-->>PO: RJCT reason
    rect rgb(255,235,238)
    PO->>LED: release hold, same key
    LED->>CORE: releaseHold
    end
    PO-->>CH: FAILED, hold released, no posting
  else FAST accepts
    RAIL-->>PO: ACSC
    rect rgb(255,248,225)
    PO->>LED: capture hold, same key
    LED->>CORE: postTransfer Dr Satish, Cr FAST payable
    CORE-->>LED: core journal id
    end
    PO-->>CH: COMPLETED, alert sent
  end
  CH-->>C: Receipt or failure notice
```

| Event | Dr | Cr | Amount | Note |
|---|---|---|---|---|
| Accepted by FAST | L-2020 Satish Everyday | L-2320 FAST outgoing payable | 50000 | Hold consumed; core journal id stored |
| FAST cycle (mock report) | L-2320 | A-1110 MAS current account | net of cycle | GL micro-batch, not per customer |
| Rejected before settlement | none | none | 0 | Hold released only |

### 1.3 Bill Payment to a registered biller, SGD 85.40

**Customer journey (Satish).** 1. Sign in. 2. Tap Pay, then Bills. 3. Choose a biller from the list ("Sunrise Utilities"; a newly added biller appears here after the cockpit change). 4. Enter the customer reference (10 digits, as on the bill); the app checks its format as he types. 5. Enter 85.40; the app shows the biller's name. 6. Review: biller, reference, amount, fee SGD 0.00. 7. Confirm (under SGD 1,000: no step-up). 8. Receipt with the biller reference and bill-payment confirmation number.

```mermaid
sequenceDiagram
  autonumber
  actor C as Customer (PWA)
  participant CH as Channel BFF
  participant PO as payment-order process
  participant RE as Rule Engine
  participant LED as Ledger (sub-ledger)
  participant CORE as Core (mock)
  participant RAIL as Mock biller registry and FAST
  C->>CH: Sunrise Utilities, ref 1234567890, SGD 85.40
  CH->>PO: start order (type BILL_PAYMENT_SG)
  CH-->>C: 202 Accepted
  PO->>RAIL: biller lookup and reference check
  alt Invalid reference
    RAIL-->>PO: format fails
    PO-->>CH: REJECTED BILL_REF_INVALID, no hold
  else Valid
    RAIL-->>PO: biller name, collection account
  end
  PO->>RE: screening, limits, step-up, rail, fee
  alt Amount at or above SGD 1,000, for example 150000
    RE-->>PO: step-up required
    PO-->>CH: AWAITING_STEP_UP (5 min timer)
    C->>CH: Confirm with passkey
    CH->>PO: step-up message (expiry rejects, nothing reserved)
  else Below threshold
    RE-->>PO: allow, rail FAST to collection account, fee 0
  end
  PO->>LED: reserve 8540
  LED->>CORE: placeHold 8540
  CORE-->>LED: hold ref
  PO->>RAIL: pacs.008 to collection account, reference in remittance info
  RAIL-->>PO: ACSC
  rect rgb(255,248,225)
  PO->>LED: capture hold, same key
  LED->>CORE: postTransfer Dr Satish, Cr FAST payable
  CORE-->>LED: core journal id
  end
  PO-->>CH: COMPLETED
  CH-->>C: Receipt
```

| Event | Dr | Cr | Amount | Note |
|---|---|---|---|---|
| Accepted by rail | L-2020 Satish Everyday | L-2320 FAST outgoing payable | 8540 | Same posting as PayNow; the biller reference travels in the message, not the ledger |
| Cycle | L-2320 | A-1110 | net | As 1.2 |

Bank habit to confirm [VERIFY]: Singapore banks settle bills by GIRO, FAST or a biller arrangement; the MVP uses FAST to the biller's collection account.

## 2. Same stages, variation points only

| Stage | Internal transfer | PayNow proxy | Bill payment |
|---|---|---|---|
| 1 Initiate | same | same | same |
| 2 Validate and enrich | own-account check, no lookup | `pay-cutoff-value-date` same; proxy lookup via directory | biller lookup and reference format (`pay-bill-validation`) |
| 3 Screen | skipped by rule (PAY-R-021) | `pay-screening` stub, no hit | same as PayNow |
| 4 Authorise | `pay-limits` INTERNAL; step-up skipped by rule | `pay-limits` PAYNOW; `pay-step-up` new payee or at or above 100000 | `pay-limits` BILL; step-up at or above 100000 |
| 5 Reserve | same (core hold) | same | same |
| 6 Route | `pay-rail-selection`: CORE_INTERNAL | FAST via PayNow | FAST to collection account |
| 7 Execute | core internal posting, no rail wait | FAST adapter, wait on pacs.002 | FAST adapter, same |
| 8 Settle and post | same (L-2020 to L-2020) | same (L-2020 to L-2320) | same as PayNow |
| 9 Notify | `pay-notification`: receipt only | alert and receipt | alert and receipt |
| 10 Reconcile | core journal match only | core, FAST cycle report | core, FAST cycle report |

Compensation is identical for all three: release the hold before capture, storno after (reversal posting) with the same key.

## 3. Add Bill Payment by configuration (cockpit demo)

All changes go through maker-checker (maker `ops.maker`, checker `ops.checker`, different people); a change takes effect without a deploy and is versioned.

**Payment-type record** (`BILL_PAYMENT_SG`, v1):

| Field | Value |
|---|---|
| typeCode / displayName | `BILL_PAYMENT_SG` / Bill payment |
| family, pinnedVersion | `payment-order`, 1 |
| beneficiaryKind | BILLER (reference required) |
| currency, channels | SGD, PWA |
| ruleSets | `pay-rail-selection` v1, `pay-limits` v1, `pay-fee-fx` v1, `pay-step-up` v1, `pay-bill-validation` v1, others as `PAYNOW_PROXY` |
| params | `stepUpThreshold` 100000, `stepUpTimeoutSec` 300 |
| status, effectiveFrom | ACTIVE, 2026-12-01 |

**Rule rows:**

| Rule set | Row (when) | Then |
|---|---|---|
| `pay-rail-selection` | type = BILL_PAYMENT_SG and currency = SGD | rail FAST, creditor account = biller collection account |
| `pay-limits` | type BILL_PAYMENT_SG, channel PWA | perTxn 1000000, daily 1000000 |
| `pay-fee-fx` | type BILL_PAYMENT_SG | fee 0, no FX |
| `pay-step-up` | type BILL_PAYMENT_SG and amount >= 100000 | step-up required (passkey), timeout 300 s |

**Biller record** (the one added live):

| Field | Value |
|---|---|
| billerId, name, category | `BLR-0002`, Island Telco Pte Ltd, Telecom |
| referenceLabel, referenceRegex | Mobile account no., `^[A-Z]{2}[0-9]{8}$` |
| collection account | bank code `9990`, account `0123456789` [A, mock bank B] |
| min / max amount | 100 / 500000 |
| status, effectiveFrom | ACTIVE, now |

Demo check: the biller appears in the PWA list at once; reference `AB12345678` for SGD 40.00 passes; `12345` fails with `BILL_REF_INVALID`.

## 4. Rule cards (one line each)

Format: Id, Given / When / Then, example. Source: R regulation, M market practice, A assumption. Full cards with parameters are written per feature.

| Id | Rule (Given / When / Then) | SGD example | Src |
|---|---|---|---|
| PAY-R-001 | Proxy payee / routed / rail FAST via PayNow | +65 9123 4567, `50000` goes FAST | M |
| PAY-R-004 | Customer limit set / today plus amount exceeds it / reject `LIMIT_EXCEEDED` | Limit `200000`, sent `180000`, new `30000`: reject | R, M |
| PAY-R-007 | Payee new (D-165: not saved, or not yet paid with a confirmation) or amount at or above threshold / authorise / step-up bound to amount and payee | Threshold `100000`; bill `150000` needs passkey | R, M |
| PAY-R-008 | Alert threshold `0` / third-party payment completes / real-time alert | `50000` PayNow: push sent | R |
| PAY-R-011 | Domestic type / priced / fee 0 | PayNow `50000`, fee `0` | M |
| PAY-R-020 | No rail answer in timeout / enquiry sent / `UNKNOWN`, hold kept, never resent | 20 s then status enquiry [VERIFY] | M |
| PAY-R-021 | Source and target both the customer's / authorise / skip screening and step-up | Everyday to Savings `20000` | A |
| PAY-R-022 | Internal type / routed / rail CORE_INTERNAL, no rail wait | `20000`, one core journal | A |
| PAY-R-023 | Biller with regex / reference entered / mismatch rejects `BILL_REF_INVALID` | `12345` vs `^[0-9]{10}$` | A |
| PAY-R-024 | Biller type / routed / FAST to collection account, reference in remittance info | `8540` to `9990-0123456789` | A [VERIFY] |
| PAY-R-025 | Proxy absent in directory / validated / reject `PROXY_NOT_FOUND`, no hold | +65 9000 0000 | M |
| PAY-R-026 | Core refuses hold (funds, restriction) / reserved / reject, Ledger runs no own balance check | Rohan `40000` vs available `30000` | M |
| PAY-R-027 | Core down at reserve, stand-in limit 0 / reserved / reject `CORE_UNAVAILABLE` | Mock core in COB mode, `50000` | M |
| PAY-R-028 | Rail rejects after hold / executed / release hold, no posting, customer told | FAST RJCT on `50000` | M |
| PAY-R-029 | Step-up pending 300 s / no answer / order EXPIRED, nothing reserved | Bill `150000`, silent 5 min | R, M |
| PAY-R-030 | Per-transaction cap per type and channel / amount above / reject `PER_PAYMENT_LIMIT_EXCEEDED` | PayNow cap `500000`, `600000` rejected | M [VERIFY] |
| PAY-R-031 | Type or customer blocked in Payment Control / initiated / reject `PAYMENT_BLOCKED` | PayNow blocked for Rohan | M |
| PAY-R-032 | Limit change / maker submits / takes effect only after a different checker approves | PayNow daily `500000` to `300000` | R (four eyes) |
| PAY-R-033 | New beneficiary added / saved / needs step-up; flagged new until first paid | Ben Lim added | M |
| PAY-R-034 | Same Idempotency-Key repeated / initiated / return the first order, no second hold | Double tap on Confirm | M |

The other rules (PAY-R-002, 003, 005, 006 and 009 to 019: MEPS+, cross-border, cooling-off, scam signals, GIRO, recurring) are out of the MVP; screening is a stub [A].

## 5. Demo seed data

| Item | Value |
|---|---|
| Tenant | `sg-demo`, model E, mock core business date 2026-12-01 |
| Customer 1 | C-1001 Satish Kumar, mobile +65 8111 0001, tier Standard, passkey enrolled |
| Satish accounts | Everyday `100-200001-1` `500000`; Savings `100-200002-9` `1000000` |
| Customer 2 | C-1002 Rohan Nair, mobile +65 8111 0002, passkey enrolled |
| Rohan accounts | Everyday `100-300001-5` `30000`; Savings `100-300002-3` `200000` |
| Beneficiary | Satish: Ben Lim, PayNow mobile +65 9123 4567, bank code `9990` account `0123456789`, added 2026-11-01 (not new) |
| Directory | +65 9123 4567 = BEN LIM (shown BEN L**); +65 9000 0000 absent |
| Biller 1 (seeded) | `BLR-0001` Sunrise Utilities Pte Ltd, Utilities, regex `^[0-9]{10}$`, collection `9990-0987654321`; Satish reference 1234567890 |
| Biller 2 | `BLR-0002` Island Telco, added live (section 3) |

Limits (minor units):

| Type | Bank per txn | Bank daily | Satish daily (own setting) | Rohan daily (own setting) | Step-up |
|---|---|---|---|---|---|
| INTERNAL_TRANSFER | 5000000 | 5000000 | default | default | never (own accounts) |
| PAYNOW_PROXY | 500000 | 500000 | 200000 | 100000 | new payee or at or above 100000 |
| BILL_PAYMENT_SG | 1000000 | 1000000 | default | default | at or above 100000 |

Scripted demo cases: Satish internal `20000` (OK); Rohan internal `40000` (insufficient funds); Satish PayNow `50000` to Ben (OK); Satish PayNow to +65 9000 0000 (proxy not found); mock FAST set to reject, `50000` (hold released); Satish bill `8540` (OK), `150000` (step-up), reference `12345` (invalid); Satish daily PayNow limit changed by maker-checker, then `30000` over `180000` rejected.

Honesty notes: the FAST limits, the SGD 1,000 step-up value, passkey as step-up factor and the settlement route for bills are bank-configurable assumptions to confirm with a partner bank.
