# Singapore payments: rails, rules and posting scheme

_Status: draft for review, 26 Nov 2026. Direction from the product owner: HORUS is the digital layer, not a core; a sub-ledger sits beside the core GL and syncs to it; adapters support several cores; web and PWA first; an MVP of a few Singapore payment journeys; one BIAN-aligned payment process with variations in the Rule Engine. Every number and every regulation detail is from memory and marked [VERIFY] until checked against the MAS, ABS and scheme rulebooks. Class of each rule: regulation (must), market practice (should), assumption (may). The service decomposition is in the [architecture overview](overview.md)._


> **Amended by [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md) (8 Dec 2026, D-076 to D-078).** HORUS Digital Bank is a digital channel that hands payments to the bank's payment hub. The landscape (section 1), the regulatory frame (section 2) and the variation matrix (section 4, with columns 5, 7, 8 and 10 now hub-side reference) remain valid domain knowledge, but in a bank with a hub the schemes, ISO 20022 messages, cut-offs, settlement, posting scheme (section 5) and reconciliation are the hub's and the core's, not HORUS's. Section 5 is kept as reference for the later HORUS Payment Hub accelerator and for model F. Stage changes are marked in section 3.
## 1. Singapore payment landscape for a retail digital bank

| Rail | Retail use case | Value limit | Hours | Settlement model | Message standard | Who connects |
|---|---|---|---|---|---|---|
| FAST (Fast And Secure Transfers) | Instant SGD account-to-account transfer | SGD 200,000 per transaction scheme cap; banks set lower customer limits [VERIFY] | 24x7 | Deferred net settlement across participants' MAS accounts in MEPS+, several cycles a day [VERIFY] | ISO 20022 `pacs.008`, `pacs.002`, return `pacs.004`, recall `camt.056` and `camt.029` [VERIFY migration date] | Banks directly to the FAST central system operated by BCS (Banking Computer Services) under the ABS and SCHA; major payment institutions (non-bank FIs) since 2021, otherwise via a sponsor bank [VERIFY] |
| PayNow | Overlay on FAST: pay a proxy (mobile number, NRIC or FIN, UEN for businesses, VPA for non-bank wallets) | Same as FAST; per-bank PayNow limit often lower, for example SGD 1,000 to 5,000 by default [VERIFY] | 24x7 | As FAST | Proxy lookup through the central addressing service (CAS) is a proprietary API [VERIFY]; payment leg is FAST ISO 20022 | FAST participants; non-banks through VPA [VERIFY] |
| GIRO (Interbank GIRO, IBG) | Batch credit (salary, supplier) and direct debit under a mandate (DDA, eDDA) | No scheme cap known; bank and mandate limits apply [VERIFY] | Business days, file cut-offs; credit typically next business day [VERIFY] | Deferred net settlement through SCHA in MEPS+ [VERIFY] | Proprietary file formats, ISO 20022 `pain.001`, `pain.008`, `pacs.003` migration status [VERIFY] | SCHA member banks via BCS; corporates through their bank |
| MEPS+ (MAS Electronic Payment System) | High-value and time-critical SGD interbank payments | No cap; used above FAST cap | Business days, about 09:00 to 19:00 SGT [VERIFY] | Real-time gross settlement in central bank money, final on settlement | ISO 20022 (MX) since about 2022 [VERIFY] | MEPS+ participants (banks with MAS accounts); others via a correspondent |
| SGQR and PayNow QR | Customer scans a merchant or person QR; SGQR+ for merchant interoperability [VERIFY] | Rail limit of the payment scheme behind the QR | 24x7 | Of the underlying scheme (PayNow, NETS, card) | EMVCo merchant-presented QR payload; PayNow tags [VERIFY] | Acquirers and NETS for merchants; PayNow QR by any PayNow participant |
| Cross-border PayNow linkages | Retail remittance to Thailand (PromptPay, 2021), India (UPI, 2023), Malaysia (DuitNow, 2023); Project Nexus multilateral planned [VERIFY all dates] | Low caps, for example SGD 1,000 per day per customer [VERIFY per corridor] | 24x7 subject to partner rail | Through settlement banks in each country, prefunded or net [VERIFY per corridor] | ISO 20022 with linkage-specific rules [VERIFY] | Participating banks that opt in, per corridor |
| SWIFT cross-border with gpi | Outward and inward remittance, any currency | No scheme cap; bank and AML limits | Business days per currency and correspondent cut-off | Correspondent banking through nostro and vostro; gpi tracker (UETR) | ISO 20022 CBPR+ `pacs.008`, `pacs.009` cover, `camt.053`, `camt.054`; MT coexistence ended Nov 2025 [VERIFY] | Bank with its own BIC; smaller players via a service bureau or a sponsor |
| Scheme cards (Visa, Mastercard, NETS debit) | Out of scope for this MVP | | | | | |

## 2. Regulatory frame that shapes the process

**Payment Services Act 2019 (PSA).** Banks licensed under the Banking Act are exempt from PSA licensing for the payment services they provide [VERIFY section]. HORUS, deployed in or for a licensed bank, provides software and is not itself a payment service provider; the bank's outsourcing obligations apply instead (MAS Guidelines on Outsourcing and, for banks, Notice 658 on outsourced relevant services [VERIFY number and effective date]): MAS audit access, exit plan, data location disclosed. A fintech running payments to the public needs a Standard or Major Payment Institution licence for account issuance, domestic or cross-border money transfer and e-money issuance; a major payment institution must safeguard customer money (trust account, bank undertaking or guarantee) [VERIFY], and personal e-money accounts carry a SGD 5,000 holding cap and SGD 30,000 annual outflow cap [VERIFY]. Regulation.

**MAS Notice 626 (banks) and Notices PSN01 and PSN02 (payment service providers): AML/CFT.** Customer due diligence, ongoing monitoring, wire transfer rules (originator and beneficiary information travels with every wire; a reduced data set below about SGD 1,500 for cross-border [VERIFY]), record keeping for five years, suspicious transaction reports to STRO through SONAR [VERIFY channel]. Sanctions: name screening of parties and payment messages against MAS targeted financial sanctions (Financial Services and Markets Act 2022 and the MAS sanctions regulations [VERIFY instrument names]); a true hit freezes the funds, never returns them. Regulation.

**MAS E-Payments User Protection Guidelines (EUPG, revised for the SRF, effective 16 Dec 2024 [VERIFY]).** Real-time outgoing transaction notifications above a threshold the customer may lower; notice of any change to contact details or security settings to the old and new contact; recipient credentials shown before confirmation (masked name for PayNow); 24x7 reporting channel; liability caps for unauthorised transactions where the customer was not negligent (about SGD 100 [VERIFY]); customer reports within 30 days and the institution investigates within 21 business days [VERIFY]. Mistaken payments: the sending institution must help recover. Market practice tied to the guidelines: a 12-hour cooling-off after a new digital token or device is activated, during which high-risk activities are blocked or limited [VERIFY]. Regulation, with guideline force.

**Shared Responsibility Framework (SRF, MAS and IMDA, 16 Dec 2024) and anti-scam measures.** For phishing scams, the bank pays first if it breached a duty (cooling-off, notification on token activation, real-time outgoing alerts, 24x7 reporting and self-service kill switch), then the telco, then the customer [VERIFY waterfall]. Banks have added Money Lock (a customer-locked balance that cannot leave digitally) and a kill switch that freezes all digital debits at once; both are market practice for the major banks [VERIFY whether mandated for all]. The Protection from Scams Act 2025 lets the police order a bank to restrict a customer's transfers [VERIFY]. Regulation plus should.

**MAS Technology Risk Management Guidelines (2021) and Notice 644 [VERIFY number].** Multi-factor authentication for high-risk transactions, incident notification to MAS within one hour, critical systems unscheduled downtime at most four hours in twelve months and recovery within four hours [VERIFY]. A 24x7 instant payment process on Horus BPM is a critical system under these numbers. Regulation.

**Cross-border reporting.** No general per-wire threshold report to MAS that I know of [VERIFY]; cross-border flows feed MAS statistical returns (MAS 610 and related [VERIFY]), and STRs cover suspicion. Physical cash movements above SGD 20,000 are reported under the CDSA [VERIFY]. Should.

**PDPA 2012 and banking secrecy.** PDPA governs consent, purpose, transfer limitation for data leaving Singapore and breach notification (to PDPC within three calendar days of assessment [VERIFY]). Banking Act section 47 banking secrecy is stricter than PDPA for customer information [VERIFY]. No general data localisation rule, but the bank must disclose data location and keep MAS access. Regulation.

## 3. The canonical payment process

The BIAN service domains map to HORUS services in section 3.1 of the [architecture overview](overview.md).

One process definition (`payment-order`, Horus BPM) serves every type. Stage 1 to 10 run forward; any failure after stage 5 enters compensation.

```mermaid
flowchart TB
  S1["1. Initiate<br/>PWA or API, pain.001 shape"]:::client
  S2["2. Validate and enrich<br/>payee, proxy, IBAN or BIC, calendar"]:::host
  S3["3. Screen<br/>sanctions, AML, fraud, scam signals"]:::engine
  S4["4. Authorise<br/>limits, step-up, approval matrix"]:::engine
  S5["5. Reserve<br/>limit counter; hub funds check (A)<br/>or core earmark (B)"]:::host
  S6["6. Route<br/>on-us or hub service level, value date"]:::engine
  S7["7. Execute<br/>submit to the bank hub, hub status"]:::external
  S8["8. Settle and post<br/>by the bank hub and core"]:::db
  S9["9. Notify<br/>customer, approvers"]:::host
  S10["10. Status matching and exceptions<br/>hub returns, recall requests"]:::obs
  H["Compliance review<br/>user task"]:::client
  C["Compensate<br/>release limit counter and earmark (B)"]:::host
  R["Rejected to customer<br/>reason and rule id"]:::client
  S1 --> S2 --> S3
  S3 -- "clear" --> S4
  S3 -- "possible hit" --> H
  H -- "false positive" --> S4
  H -- "true hit; freeze and STR by hub and core" --> R
  S4 -- "denied" --> R
  S4 -- "allowed" --> S5 --> S6 --> S7
  S7 -- "accepted" --> S8 --> S9 --> S10
  S7 -- "rejected" --> C
  S7 -- "timeout, unknown" --> S10
  S10 -- "return or recall accepted" --> C
  C --> S9
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
```

| Stage | Task type | Sync or async | Rule sets | Events (`payments.order.*.v1`) | Timeout and failure |
|---|---|---|---|---|---|
| 1 Initiate | Human (customer or business maker) through PWA; system for API and scheduler | Sync to `202` | none | `initiated` | Idempotency-Key per intent; duplicate returns the first order |
| 2 Validate and enrich | System; proxy lookup is an external service task | Sync, budget 2 s | `pay-cutoff-value-date` (calendar) | `validated` or `rejected` | Proxy not found: reject with reason; CAS timeout: retry once, then ask the customer to retry, no order kept open |
| 3 Screen | System; human user task on possible hit | Sync for instant (budget about 1 s); async wait for review | `pay-screening`, `pay-scam-signals` | `screened`, `screening-hold`, `blocked` | Screening down: instant payments fail closed (reject, retry later); batch waits |
| 4 Authorise | System for limits; human for step-up (customer) and approvals (business approvers) | Sync for limits; async wait for step-up (5 min) and approval (to cut-off) | `pay-limits`, `pay-step-up`, `pay-cooling-off`, `pay-approval-matrix` | `authorised`, `approval-requested`, `approval-expired` | Step-up not completed in 5 min: order expires; approval not given by cut-off: expire or roll per rule |
| 5 Reserve (ADR-0008, D-080: limit counter always; the hub checks funds by default, pattern A; a channel core earmark through `core-acl` only in pattern B) | System | Sync, budget 1 s; TX1 claim, call outside any DB transaction, TX2 record | none | `authorised` (was `funds-reserved`) | Pattern A: the channel reserves no money; insufficient funds come back from the hub at submission as `AM04` (`INSUFFICIENT_FUNDS`). Pattern B: earmark refused: reject; core unavailable: reject, the customer retries; no earmark, no submission. Stand-in is the bank's (D-081) |
| 6 Route | System (decision) | Sync, in transaction | `pay-hub-routing` (was `pay-rail-selection`), `pay-fee-fx`, `pay-cutoff-value-date` | `routed` | No eligible service level: reject and release; after cut-off: wait to next value date (timer). The hub chooses the scheme (ADR-0008) |
| 7 Execute | System, external service task through `payment-hub-acl` (ADR-0008, D-079) | Async wait-state, correlated on `paymentId` and UETR | none | `routed`, `sent`, `settled`, `failed`, `status-unknown` | No hub answer within the hub status timeout: query hub status, never resubmit; still unknown: `status-unknown`, to status matching, earmark kept. Scheme timeouts and `pacs.028` are the hub's |
| 8 Settle and post | The bank's hub and core (ADR-0008); the digital bank only receives the settled status | Hub event | none | `settled` | Posting failures, suspense and retries are the hub's and core's |
| 9 Notify | System | Async | `pay-notification` | `notified` | Delivery failure retried; SRF requires real-time outgoing alerts |
| 10 Status matching and exceptions | System matching of every order to one final hub status by T+1; human (operations) for breaks and recall requests; the hub runs scheme reconciliation, returns and gpi investigations (ADR-0008) | Async, long-running (days) | `pay-return-handling` | `returned`, `recall-requested`, `recall-answered` | Status break: T+1 to operations; settlement breaks and write-offs are the hub's |
| Compensate | System; manual compensation raises an operations task | Async, LIFO over completed steps | `pay-return-handling` | `compensated`, `compensation-failed` | Each compensation is idempotent with its own key; failure raises an incident, never silently drops |

Payment order lifecycle (names as of 28 Nov 2026; [ADR-0008](../adr/0008-channel-stops-at-payment-hub.md) sets the target lifecycle `INITIATED`, `VALIDATED`, `AUTHORISED`, `ROUTED`, `SENT`, `SETTLED`, `FAILED`, `RETURNED`; the full target state table, with `PDNG` and the rule for a final "not found", is the [payment flow design](payment-flow-design.md) section 4.4, which wins where this diagram differs):

```mermaid
stateDiagram-v2
  [*] --> INITIATED: pain.001 shape accepted, Idempotency-Key recorded
  INITIATED --> REJECTED: validation, screening block or limit denial
  INITIATED --> PENDING_REVIEW: possible sanctions or scam hit
  PENDING_REVIEW --> INITIATED: false positive cleared by compliance
  PENDING_REVIEW --> BLOCKED: true hit, freeze and STR by hub and core
  INITIATED --> PENDING_APPROVAL: step-up or approval matrix
  PENDING_APPROVAL --> EXPIRED: step-up or approval not given in time
  PENDING_APPROVAL --> RESERVED: authorised, earmark in pattern B
  INITIATED --> RESERVED: authorised without challenge
  RESERVED --> SCHEDULED: value date later or after cut-off
  SCHEDULED --> RESERVED: value date reached, checks re-run
  RESERVED --> SENT: hub accepted or pending (PDNG)
  RESERVED --> UNKNOWN: submit timed out
  SENT --> COMPLETED: hub reports settled
  SENT --> FAILED: hub rejected, final, earmark released
  SENT --> UNKNOWN: no hub answer after status query
  UNKNOWN --> COMPLETED: status matching finds it settled
  UNKNOWN --> FAILED: rejected, or not found after validUntil where the hub honours it
  COMPLETED --> RETURNED: hub return or accepted recall, customer credited back by the hub
  REJECTED --> [*]
  EXPIRED --> [*]
  FAILED --> [*]
  RETURNED --> [*]
  COMPLETED --> [*]
```

## 4. Variation matrix

Stages as in section 3. "Std" means the standard step with that payment type's parameters. Since ADR-0008, columns 7 (Execute), 8 (Settle and post) and 10 (Reconcile) are hub-side reference: the bank's hub and core do them, and HORUS only submits, receives statuses and matches them. Column 5 is a hub funds check in pattern A (the default) and a core earmark only in pattern B (D-080). A switch between journeys (for example from a PayNow link to SWIFT) is never silent: it is a new quote and a new confirmation by the customer, before step-up (D-078).

| Payment type | 1 Initiate | 2 Validate | 3 Screen | 4 Authorise | 5 Reserve: hub funds check (A); core earmark only in pattern B | 6 Route | 7 Execute (hub-side) | 8 Settle and post (hub-side) | 9 Notify | 10 Reconcile (hub-side) |
|---|---|---|---|---|---|---|---|---|---|---|
| PayNow to proxy (out) | Single, PWA | Proxy lookup, show masked name | Sync, fail closed; scam signals | Limits, step-up for new payee, cooling-off | Hub funds check (A); core earmark in pattern B | Fixed: FAST | FAST adapter, seconds | Customer leg real time; GL micro-batch | Real-time alert | FAST cycle report |
| FAST to account (out) | Single | Bank code and account format; no name check [VERIFY] | As PayNow | As PayNow | Hub funds check (A); core earmark in pattern B | FAST if amount at or below cap | FAST adapter | As PayNow | Real-time | As PayNow |
| GIRO credit batch (out, business) | File or bulk, maker | Per line validation; file accepted with line rejects | Per line, async | Approval matrix on file total | One earmark for the file total | GIRO by rule; value date by cut-off | GIRO file, next business day | Debit once, credit many | Approver and maker | Per line status, returned lines |
| GIRO direct debit (in, mandate) | Mandate set up by customer (eDDA); debit initiated by the biller's bank | Mandate exists, within mandate limit | Light (domestic, known biller) | Mandate limit, no step-up | None (debit applied in batch) | Inbound, no routing | Receive file, apply, unpaid file back | Dr customer, Cr GIRO payable | Debit notice | Unpaid and returned items |
| MEPS+ high value (out) | Single or business | Purpose code, beneficiary BIC | Sync with human review allowed | Approval matrix; step-up always | Hub funds check (A); core earmark in pattern B | MEPS+ above FAST cap or by customer choice | MEPS+ adapter, business hours | Gross, final; real time | Real-time | MAS account camt.053 |
| Scheduled or recurring | Scheduler starts the instance on value date | Re-validate payee on each run | Re-screen each run | Limits on run date; no step-up (consented at set-up) | On run date | By rule on run date | Per resolved rail | Per rail | Pre-notice and result | Per rail |
| Cross-border PayNow linkage (out) | Single | Foreign proxy lookup through linkage | Full, cross-border wire data | Corridor cap, step-up | Hub funds check (A); core earmark in SGD in pattern B | Linkage if corridor and amount eligible; otherwise offer SWIFT as a new quote and a new confirmation, never a silent fallback | Linkage adapter | FX at quoted rate; Dr customer SGD | Real-time with rate | Linkage settlement report |
| SWIFT outbound | Single, charge option OUR, SHA, BEN | BIC, IBAN where needed, purpose | Full, human review common | Limits, step-up, approval for business | Hub funds check (A); core earmark incl. fee and FX in pattern B | SWIFT; cut-off per currency | SWIFT adapter, gpi UETR | FX and fee; nostro on debit advice | gpi status updates | Nostro camt.053 and camt.054; investigations |
| Inbound FAST or PayNow credit | Rail message in | Account or proxy owner, status open | Sync screening of payer name | none | none | none | Accept or reject in seconds | Credit customer at once; unmatched to suspense | Credit alert | FAST cycle report |
| Inbound GIRO credit | File in | Per line | Batch | none | none | none | Apply on value date | Credit per line | Credit alert | GIRO settlement |
| Inbound MEPS+ | Message in | Account | Sync, review allowed | none | none | none | Apply | Credit; gross | Credit alert | MAS camt.053 |
| Inbound cross-border PayNow | Message in | Proxy owner | Full, originator data check | none | none | none | Apply | Credit in SGD | Credit alert | Linkage report |
| Inbound SWIFT | MX in | Account, name match | Full, human review common | none | none | none | Apply or return | FX to account currency; charges | Credit alert | Nostro statement; returns |

## 5. Sub-ledger beside the core GL

> **Superseded for the digital bank by ADR-0008 (D-076); the sub-ledger is dropped by D-080 (9 Dec 2026).** In a bank with a payment hub, the posting scheme, clearing accounts, suspense, FX legs, GL sync and the three reconciliation matches below belong to the hub and the core. D-080 drops the sub-ledger from the digital bank and keeps only a thin register in `payments` (core hold references with our idempotency keys, limit usage, Money Lock requests with the core lien reference). This section is kept as reference for the later Payment Hub accelerator and for model F (fintech on a partner bank).

Two operating models. **Model E** (existing bank on its core): the core owns the customer balance of record, the available balance and the holds, because branch, cards and batch debit the same account; the HORUS Ledger is the payment sub-ledger: payment-level legs, rail clearing positions, suspense, fees, FX detail, reconciliation. **Model F** (fintech on a partner bank): the HORUS Ledger holds customer balances (PSA account issuance or e-money) and holds; the partner bank holds the pooled safeguarding account and sponsors the rail; the sum of customer balances must stay at or below the safeguarded amount daily.

Proposed new accounts for a Singapore tenant (assumption): A-1110 MAS current account (MEPS+); A-1120 Nostro USD; A-1230 FAST incoming receivable; A-1240 GIRO incoming receivable; L-2320 FAST outgoing payable; L-2330 GIRO outgoing payable; L-2340 Outward remittance clearing (SWIFT and linkages); A-1510 FX position per currency; R-4050 FX margin income. Existing: L-2020 customer CASA (core of record in model E), L-2910 unapplied credits, L-2930 return and recall clearing, A-1910 unreconciled outgoing, R-4020 fees, L-2410 tax payable (GST on payment fees [VERIFY: many are exempt financial services]), E-5020 rail fees.

| Payment type, example | Earmark (stage 5) | Execute accepted (stage 7 to 8) | Settle | Return or recall |
|---|---|---|---|---|
| PayNow or FAST out, SGD 500 | Hold SGD 500 on the core account (model E) or Ledger hold (model F); no posting | Dr L-2020 500, Cr L-2320 500; hold consumed in the same posting | Per FAST cycle, net: Dr L-2320, Cr A-1110 | Rejected before settlement: release hold, no posting. Returned after: Dr A-1230 500, Cr L-2930 500; Dr L-2930, Cr L-2020 |
| Inbound FAST, SGD 500 | none | Dr A-1230 500, Cr L-2020 500 at once; unknown payee Cr L-2910 | Dr A-1110, Cr A-1230 per cycle | Return of unapplied: Dr L-2910, Cr L-2320 |
| GIRO credit batch, 100 lines, SGD 300,000 | One hold of SGD 300,000 | Dr L-2020 300,000 once; Cr L-2330 per line | Next business day: Dr L-2330, Cr A-1110 | Line returned: Dr A-1240, Cr L-2930; Dr L-2930, Cr L-2020 |
| GIRO direct debit in, SGD 120 | none | Dr L-2020 120, Cr L-2330 120 | Dr L-2330, Cr A-1110 | Unpaid (no funds): no posting, unpaid record back; dispute refund within mandate rules [VERIFY]: Dr A-1240, Cr L-2020 |
| MEPS+ out, SGD 500,000 | Hold SGD 500,000 | On MEPS+ settlement confirmation: Dr L-2020, Cr A-1110 (gross, final) | Same posting; no net cycle | Only by a new payment from the beneficiary bank: Dr A-1110, Cr L-2930 then to customer |
| SWIFT out, USD 10,000, SHA fee SGD 20, customer rate 1.3500, mid 1.3450 | Hold SGD 13,520 | Dr L-2020 SGD 13,520; Cr A-1510 SGD 13,450; Cr R-4050 SGD 50; Cr R-4020 SGD 20. Dr A-1510 USD 10,000, Cr L-2340 USD 10,000 | On nostro debit (camt.054): Dr L-2340 USD 10,000, Cr A-1120 USD 10,000; correspondent fee Dr E-5020, Cr A-1120 | Returned USD 9,975 after charges: Dr A-1120, Cr L-2930 USD; reconvert at buy rate to SGD, Cr L-2020; fee refund per policy |
| Cross-border PayNow, SGD 500 | Hold SGD 500 plus fee | As SWIFT with L-2340 in SGD (prefunded linkage) [VERIFY settlement currency] | Per linkage settlement report | As SWIFT |

Sync to the core:

| What | Owner of record (model E) | Sync mode | Why |
|---|---|---|---|
| Customer balance, available balance, holds | Core | Real time per transaction, requested by the process from the Ledger and performed by `core-acl` for the Ledger (place hold, post with hold reference) | Other channels spend the same balance; an earmark only in the sub-ledger allows double spending |
| Rail clearing, suspense, FX position, fee detail | HORUS sub-ledger (detail); core GL (totals) | Micro-batch GL journal per FAST cycle or every 15 minutes [A], plus end-of-day control journal | Core GL needs totals, not millions of lines; per-cycle batches match the rail settlement |
| Business date, holidays | Core for the bank's date; SGD calendar from the bank | Read at start of day and on change | Value dating must agree with the core |
| Statutory GL, MAS returns | Core | n/a | HORUS never replaces it |

The payment process talks only to the Ledger (ADR-0004). The Ledger owns the `CorePort`; `core-acl`, through the backend for the bank's core, performs the hold, post, reverse, query and sync against the core. The process therefore does not know the operating model or the core family. The Ledger reads the tenant setting (model E or F) and either delegates to the core ACL (model E) or acts on its own holds and balances (model F). Model F has no core hop for customer legs; the partner bank moves pooled funds outside the payment path.
The ledger stages are: earmark (reserve), execute (pacs.008 and acceptance), post (capture), sync (per transaction for customer legs, micro-batch for GL), and reverse (release or storno). The Ledger forwards one process request as at most one core call per stage, using the process key, so the core's idempotency and the Ledger's idempotency use the same key. A rail acceptance is never unwound because the core rejected: the posting stays in suspense and retries (see the failure table in section 4 of the [architecture overview](overview.md)).

One step that the Ledger can only pass through: in model E the customer-level hold and the available balance belong to the core, because other channels spend the same account. The Ledger holds only a mirror earmark and a shadow balance, and forwards `placeHold`, `amendHold` and `releaseHold` unchanged. If the core rejects the hold (restriction, insufficient funds), the Ledger returns that result to the process rather than deciding it. In model E the Ledger runs no balance check of its own.

**Reconciliation.** Three matches, all at tolerance zero: (1) sub-ledger to core, per transaction on the core journal id plus daily control totals per mapped GL; (2) sub-ledger to rail, FAST and GIRO settlement reports per cycle, MEPS+ messages, linkage reports; (3) settlement accounts to statements: MAS account `camt.053` for A-1110, nostro `camt.053` end of day and `camt.054` intraday advices for A-1120. Breaks age in A-1910 and L-2910 per Ledger P-07.


| | Existing bank on its own core (model E) | Fintech on a partner bank (model F) |
|---|---|---|
| Hold | Core: lock, lien or amount block, by core product [VERIFY terms] | HORUS Ledger hold |
| Customer posting | Core published API or integration gateway [VERIFY] | HORUS Ledger; partner bank moves pooled funds |
| 24x7 instant | Core close-of-business may block posting; needs stand-in with a risk limit and catch-up | Native |
| Rail connection | Usually the bank's own, possibly through its payment hub | Partner bank as sponsor, or MPI direct access [VERIFY] |
| GL of record | Core | Fintech's finance system; HORUS export |
| Extra control | Daily sub-ledger to core control totals | Daily safeguarding check: customer balances at or below pooled account |

**Minimum `core-acl` capability set** (the `CorePort` behind the Ledger; the payment process never calls it; every `core-acl` backend must pass the same contract tests): `getAccount` (status, currency, name for payee confirmation, restrictions); `getAvailableBalance`; `placeHold`, `amendHold`, `releaseHold` with expiry; `postTransfer` with hold reference, value date and idempotency key; `reversePosting`; `queryPosting` by key (used after a timeout); `getBusinessDate` and holiday calendar; `availability` (online, COB, stand-in); `postGlBatch` for internal-account journals; a posting feed or statement extract for reconciliation; events for account block and closure. Non-functional: idempotent on key, p99 at or below 300 ms for the instant path [A], and a declared stand-in mode.

## 6. Domain risks

Three domain risks for the MVP:
1. **The core is not 24x7.** Instant payments run around the clock; Most cores have close-of-business windows and their own hold semantics. Without stand-in rules (who bears the risk, what limit, how catch-up posts) a bank's operations team will reject the design. The `simulated` backend of `core-acl` must have a COB mode from day one.
2. **Scam liability under the SRF and EUPG.** Cooling-off, real-time alerts, kill switch, payee name display and transaction signing are duties with money attached. A demo without them looks unfinished to any Singapore risk team, and screening plus scam checks must fit inside the FAST time budget.
3. **Rail fidelity and access.** Our `simulated` ACL backends are written from memory of ISO 20022 usage guides we have not seen; FAST, PayNow CAS and MEPS+ specifications and certification are held by the participant bank. Wrong message variants or status codes will surface late. Get the bank's rulebooks and test packs through the design partner before journey 2 is built.