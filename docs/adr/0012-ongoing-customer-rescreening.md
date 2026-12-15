# ADR-0012: Ongoing customer re-screening: `customer` owns the job, the case and the restrict API

- Status: Proposed, revised 2026-12-15 after the security review (H1 to H5, M1, M3 to M5, L1 to L3) the product decisions of Mai on #496, the answers of the banking domain expert (Bảo) and the approval of the security review (An); the product owner accepts the three items in "Decisions needed"
- Date: 2026-12-15
- Deciders: architecture (proposes), banking domain expert (control), security review (reviews the build), product owner (accepts)
- Scope: `services/customer` (schema `cus_rescreen_*`, `cus_screening_case`, `cus_control_change`; API `/api/v1/operator/...`; AsyncAPI `customer.eligibility-changed.v1` and `customer.control-audit.v1`), `libs/adapter-sdk` (screening adapter additive endpoints and the mock), `process/payment-process` (eligibility recheck), `services/payments` (refuse on the customer facts), `deploy/keycloak` (client `customer-operator`, role `compliance-operator`), `horus-commons` (`OperatorSession`)
- Related: D-101 (operators, API only), D-103 (profile values), D-110 (own-account exemption), ADR-0008 (the channel stops at the payment hub), D-022 (downward calls only), D-031 (topics), D-107 (open enums), `docs/THREAT-MODEL.md` R-02

## Context

The review of #495 found that nothing in the platform ever sets a customer's `restricted` flag or `status = SUSPENDED` (`services/customer/src/main/resources/db/migration/V2__customer_parties.sql`; the only writers are seed data). Screening exists only per payment (`POST /screening/v1/screen`, `libs/adapter-sdk/api/screening-adapter.yaml`): it takes a payment counterparty name and has no link to a customer record. A customer who was clean at onboarding and appears on a sanctions or watch list next week is therefore never stopped.

This matters more since D-110. An own-account transfer skips name screening because "the customer was screened at onboarding and is under ongoing monitoring". The second half of that sentence is false today. `ScreeningService.isPlainOwnTransfer` (`process/payment-process/.../ScreeningService.java:85-98`) exempts only an `ACTIVE`, unrestricted customer, so the exemption is safe exactly when something sets those flags. This design supplies it. It is a hard gate for the M2 exit.

Facts about the code today that shape the design:

- `customer` owns `cus_party.status` and `cus_party.restricted`, serves them on `GET /api/v1/parties/{partyId}/payment-facts`, and has a transactional outbox on topic `customer.events.v1` (`cus_outbox`).
- `payment-process` reads those facts live on every payment start (`RestCustomerGateway`, rule set `pay-eligibility`: E1 refuses `restricted` with the generic `ACCOUNT_RESTRICTED`, and any non-`ACTIVE` status). There is no cache, so a flag takes effect on the next start.
- `payments-bff` already raises customer alerts from payment events, so anything on a shared customer topic can reach a customer-facing path (see decision 6).
- `payments` reads only `fullName` from the same facts (`RestCustomerDirectory.holderName`). It does not check `restricted` or `status` when it accepts an order. Enforcement therefore rests on one service.
- The operator pattern exists in `payments`: `OperatorSession` (customer-free token, operator client in `azp`, realm role, a person and not a service account) guards `/api/v1/operator/**`, and `BankLimitService` does propose, approve and reject with a different second person, one audit row and one outbox event per step in the same transaction.
- The screening ACL (`screening-adapter.yaml`) is stateless and payment-shaped. It has no list version and no batch.

## Options considered

### Who owns the job, the case and the restrict API

| Option | For | Against |
|---|---|---|
| A. `payment-process` owns re-screening | Already calls the screening ACL | It is the process layer: it would need the whole customer base, so it would read `customer`'s data or duplicate it. A control on customers would live in the payment path. Rejected |
| B. `customer` owns the job, the case and the API; screening is a port to the ACL (chosen) | Owns the party and both flags, so the flag change, the audit row and the event share one local transaction. No second copy of the customer base. Downward call to an adapter (D-022). One service fewer than C | Case handling is not strictly customer data. `customer` grows a module. Mitigated by a self-contained `screening` module under the hexagonal layout (ADR-0002) with its own tables, so it can be lifted into a `compliance` service later |
| C. New `compliance` service owns the job and the case, `customer` owns only the flag | Cleanest long-term boundary | Two writes across two services (case decision, then flag), so a saga or a callback for a one-bit change; the flag setter still needs an API in `customer`; an eleventh service and its image, chart and pipeline in M2. Deferred, not rejected |

Chosen: B. The decision to restrict stays a state change on the customer aggregate, which `customer` already guards. If a bank brings its own case tool, it replaces the case module behind the same restrict API.

### How the run is triggered

| Option | For | Against |
|---|---|---|
| 1. Poll `GET /screening/v1/lists` for list versions, plus a scheduled sweep (chosen) | Works with any provider that exposes a version; the same path serves demo and production; one lease-guarded scheduler | Detection delay up to the poll interval (default 15 minutes, profile value) |
| 2. Provider pushes a list-updated event | No delay | Not every bank gateway can; needs inbound auth and a queue. Later, as an extra trigger onto the same run use case |
| 3. A demo endpoint that starts a run | Trivial | Proves nothing about the real trigger. Kept only as the mock's `POST /control/list-update` that bumps a version, so option 1 is what runs |

### How a confirmed hit changes the customer

| Option | For | Against |
|---|---|---|
| i. The job sets the flag on a true hit | Fast | A name match is not an identity. Locks out innocent customers; no second pair of eyes (non-negotiable 4) |
| ii. An operator proposes, a different operator approves (chosen) | Maker-checker, audit, reuse of the `payments` pattern | Latency of human review; the case ageing is the control (see M2 and later) |

### How several controls on one party combine

| Option | For | Against |
|---|---|---|
| a. One `restricted` boolean and one `status` (the first draft) | No new table | One case's LIFT clears a restriction another case or a fraud suspend still needs (review H1). Rejected |
| b. Refuse LIFT while another case is RESTRICTED | Small | Does not cover holds from outside this module (fraud, conduct, a later control); the guard is a query that every new control must remember |
| c. A hold ledger: one row per active control, the effective restriction is the union of the open holds (chosen) | A LIFT releases only its own hold; a new control source adds a row, not a rule; the audit shows why a party is restricted | One table and a projection to keep in step, inside the same transaction |

## Decision

1. **`customer` owns three things.** The re-screening run (job and watermark), the screening case, and the controls API that changes `restricted` and `status`. No other service writes `cus_party`. `payments` and `payment-process` only read the facts and react to the event. No shared database: all other services get the result by API (`payment-facts`) or event (`customer.eligibility-changed.v1`).
2. **A run screens the whole base against the current list versions.** One run is one row with a `run_id`, the trigger (`LIST_UPDATE`, `PERIODIC`, `MANUAL`), the **list versions it screened against**, a keyset cursor and counters. A run is resumable and sequential per tenant (a row lease with `FOR UPDATE SKIP LOCKED`, so replicas never double-run). Each page of parties is read in a short transaction; the call to the screening ACL happens with **no transaction and no lock open**; a hit is written with its case and outbox row in a second short transaction. Only hits are written, so a clear customer costs no write. A page is trusted only after the completeness check of decision 10.
3. **A hit opens a case; a flag changes only through a hold.** Cases are de-duplicated on `(tenant, party, list, entry)` while open; a later run that sees the same match only advances `last_seen_run_id`. Every case keeps `run_id` and `list_versions` of the run that found it. The one automatic effect is the interim hold of decision 9, which only maker-checker can drop. A case is a compliance record, so it never carries the match detail into any customer-facing facts.
4. **Controls are holds; the effective restriction is the union of the open holds** (H1). A hold is one row in `cus_party_hold` with `kind` (`RESTRICT`, `SUSPEND`, or `INTERIM`, see decision 9), the `source` that placed it (a case id, or another control such as fraud) and a state (`ACTIVE`, `RELEASED`). `cus_party.restricted` and `cus_party.status` stop being written by hand and become a **projection** of the holds, recomputed in the same transaction under a row lock on the party: `restricted` is true if any `ACTIVE` hold of kind `RESTRICT` or `INTERIM` exists; `status` is `SUSPENDED` if any `ACTIVE` `SUSPEND` hold exists, else the party's lifecycle status (a new column `lifecycle_status`, which keeps what the party was before any hold, for example `ACTIVE`). A hold is placed and released only by its own source. **A LIFT releases the hold of its own case and nothing else**: if another hold still covers the party, the projection stays restricted, the LIFT response says so (`stillHeldBy: count`, no ids to a caller without the case role), and the case closes. What LIFT restores is therefore always the recomputed value, never a stored `previous`. Seed rows with `restricted = true` get a `LEGACY` hold in the migration so the projection does not clear them. Tests: sanctions case and conduct case hold one party, lifting the conduct case leaves `restricted = true`; a fraud `SUSPEND` survives a sanctions LIFT; releasing the last hold restores `lifecycle_status`.
5. **Disposition is maker-checker, bound and serialised** (M3). An operator proposes one of `RESTRICT`, `SUSPEND`, `DISMISS` or `LIFT` (the last only on a case that owns an active hold). A different operator approves or rejects. The service, not the controller, refuses a self-approval. Rules:
   - The proposal is immutable after `PROPOSED` (action, reason, case, `case_version`, a hash of them stored in the row). Approve and reject take no body that can change them; reject takes only its own reason.
   - Approval runs in one transaction that first locks the proposal row, the case row and the party row in that order (`SELECT ... FOR UPDATE`), then re-reads the case: if its `version` is not the `case_version` of the proposal (a run advanced `last_seen_run_id`, another proposal landed, the case closed) the approval fails `409 CASE_CHANGED` and the maker must re-propose. Two checkers approving at once: the second waits for the lock, sees `status <> PENDING` and gets `409 PROPOSAL_NOT_PENDING`. A concurrency test with two threads proves exactly one applies.
   - Inside the transaction: the hold is placed or released, the party projection is recomputed, the case moves, the audit rows are appended, and the outbox rows are written (decision 6).
   - `Idempotency-Key` is required on propose, approve and reject, per tenant and operation; a replay returns the stored result and writes nothing.
   - **One role or two for `DISMISS` and `LIFT`** (An, M3d; decided by Bảo). The mechanism ships in M2 as the profile value `rescreen.roles.mode`: `SINGLE` (maker and checker both `compliance-operator`, different people) or `SPLIT` (`compliance-analyst` proposes, `compliance-approver` approves). **The demo profile is `SINGLE`. The bank profile defaults to `SPLIT`, and `SPLIT` is its floor**: the validator refuses `SINGLE` in a bank profile at startup. The switch ships in M2; until the settings API exists (later slice) it changes only through the reviewed profile with the startup floors. With `SINGLE` any operator can approve another's dismissal of a true hit, so residual risk (6) in R-02 applies to the demo only and `SPLIT` is a gate before any bank pilot.
6. **Operators sign in as persons, through a client of their own, and every other token is refused** (H2). `OperatorSession` and `OperatorProperties` move to `horus-commons` (`common-web`), each service binding its own prefix. The rule is the one in `payments` (`OperatorSession.allows`: no `customer_id` claim, not a `service-account-` user, `azp` in the allowed clients, the role in `realm_access.roles`, a non-blank subject), with these changes:
   - **Realm spec** (`deploy/keycloak/horus-bank-realm.json`), client `customer-operator`: `publicClient: true`, `standardFlowEnabled: true` with PKCE `S256` required, `directAccessGrantsEnabled: false`, `implicitFlowEnabled: false`, `serviceAccountsEnabled: false`, `fullScopeAllowed: false`, exact redirect URIs, access token lifespan 300 s, no refresh beyond the SSO session of the bank profile. Its default client scopes carry only `profile`, `roles`, `tenant` and `customer:screening-operator`; it holds no `svc:` scope and no customer scope. The role `compliance-operator` is mapped only to this client's scope, so a `payments-operator` sign-in never carries it. **Step-up for approve** (the validator and the bank-profile refusal ship in M2; enforcement of MFA in the Keycloak flow is a later slice and a gate before any bank pilot): the approve and reject routes require an `acr` of at least the profile value `operator.stepUpAcr` (MFA, enforced in the Keycloak browser flow); in the demo realm the value is the basic level, in a bank profile the validator refuses a basic level.
   - **Seeded users** (`compliance-maker`, `compliance-checker`) and their passwords exist in the demo realm file only. A `bank` profile refuses to start if the realm import or the property set contains them (startup check on the realm name and on the seeded usernames).
   - **Deny by default.** In `customer`, `customer.operator.role` and `customer.operator.clients` have **no default** and are `@NotEmpty` with non-blank members; an unset or empty value fails startup, and if a bad value ever reaches runtime `allows` returns false (deny all). `payments` gets explicit values in its own `application.yml` instead of the current defaults, so the shared class has no default that opens a door. A route needs the session and the role: there is no route without `@PreAuthorize`, enforced by an ArchUnit test over `/api/v1/operator/**`.
   - **Separation of operator families**: `azp == customer-operator` and role `compliance-operator` on every `/api/v1/operator/screening/**` route; `payments-operator` holds neither, so each family is refused on the other's routes.
   - **Tenant from the token only.** The tenant claim sets the tenant; no path, query or body field can. A case, proposal or run id of tenant A with a token of tenant B returns `404` (not `403`, so existence does not leak).
   - **Negative tests**, each a named test: in `customer`, a `payments-operator` token, a customer token, a service token, a token with the wrong `azp`, a token with the role but a missing `acr` on approve, and empty properties are all refused on every screening route; in `payments`, a `customer-operator` token is refused on every `/api/v1/operator/**` route; cross-tenant `404` on cases, proposals and runs; `tools/smoke.sh` gets the edge check (the edge does not route `/api/v1/operator/**`, as for `payments`) and a token check per direction.
7. **Reaction in other services, with a neutral event and no leak** (H3).
   - `payment-process` already refuses at start. M2 adds `pay-eligibility-v1` with `scope: RECHECK` in front of the hand-off to the hub (the same pattern as `pay-account-validation-v1` `RECHECK`), so an order that waited for a step-up or review when the hold was placed is refused.
   - `payments` adds a check on `restricted` and `status` from `payment-facts` when it accepts an order, a proxy registration and a hold, fail closed on an unreadable answer.
   - **Standing and future-dated orders must pass the RECHECK in M2** (Bảo). Each scheduled path (standing order, future-dated order, scheduled retry) starts through `payment-process` at execution time and so reaches `pay-eligibility-v1` `RECHECK`; the acceptance check names each path and has one test per path. A path that cannot reach the RECHECK is a `BLOCKING` finding for the M2 exit, not a residual risk.
   - **Recall rule** (Bảo). The cut-off is the **commit time of the hold** (the transaction that places the `INTERIM` or final hold). An order not yet released to the rail at that time is cancelled **through the hub**, by hand by compliance in M2 (the hub's `cancel`, ADR-0008; the runbook lists the steps); automatic proactive cancel by event is a later slice. An order at `ACCP` or later is **not reversed**; compliance reviews it and decides on any bank action outside this design.
   - **Inbound credits** (Bảo). A credit to a restricted party is **accepted and held**: no auto-reject, no auto-return, and **no notice to the customer or to the sender** (no tipping-off). This is documented policy in M2; the platform has no ledger lien of its own, so the funds are held by the bank's core lien, and enforcement waits for that lien (a later slice). Until then the control is the policy and the compliance review, and it is a named residual risk in R-02.
   - The D-110 exemption (`isPlainOwnTransfer`) needs no change: it already reads `status` and `restricted` per payment and screens on any doubt. `customer` also refuses `payee` and `proxy-ownership` writes for a restricted party.
   - **Two streams, two topics, two ACLs.** (1) `customer.eligibility-changed.v1` on topic `customer.controls.v1` is the *minimal fact*: `partyId`, `restricted` and `status` as effective after the change, `version` (the party's monotonic version, so a consumer ignores an older event) and `effectiveAt`. It has no reason, no case, proposal, maker or checker id, no hold kind. It replaces the draft name `customer.restricted.v1` (never shipped); lifting is the same event with the new effective values. Its topic ACL allows only the service accounts of `payment-process` and `payments`. (2) `customer.control-audit.v1` on topic `customer.control-audit.v1` (a later slice; in M2 the database audit is the record) carries the audit rows (decision 11): case, proposal, maker, checker, run, reason code, list versions. Its ACL allows only the audit sink. Neither is on the shared `customer.events.v1`.
   - **No customer-facing consumer may read either topic.** `payments-bff` and any alert or support dashboard are denied by ACL and by an ArchUnit rule on consumer declarations. The customer alert is not driven by the event: it is raised from the **refusal of a payment**, as a neutral "payment not possible" trigger that is the same for every refusal reason.
   - **Refusal wording.** `ACCOUNT_RESTRICTED` is a code between services only. The BFF maps it, with every other eligibility refusal, to one generic customer code and wording; the code never appears in a customer response body, log line sent to support tooling, or alert text. Test: a contract test on the BFF that the customer response for a restricted party is byte-identical in shape to another eligibility refusal, and that no response body contains `RESTRICT`, `SANCTION`, `COMPLIANCE` or `case`.
   - **Contract test**: the JSON Schema of both events is checked against a deny-list (`reason*`, `case*`, `proposal*`, `maker*`, `checker*`, `list*`, `score*`, `entry*`, `kind`, `source`) on `customer.eligibility-changed.v1`; adding a field needs a decision in this ADR.
   - **Cache rule**: no cache of `payment-facts` ships unless it is invalidated by `customer.eligibility-changed.v1` and has a maximum age (profile value, default 60 s). Today there is none, so staleness is below one in-flight call.
8. **Profile values, not constants, and changing them is controlled** (D-103, H4). Keys: poll interval, periodic sweep interval, page size, concurrency, `rescreen.minScore`, whether a `POSSIBLE_HIT` opens a case or only a `TRUE_HIT`, case ageing alarm, which of `RESTRICT` and `SUSPEND` the bank enables, `rescreen.interimHold.*`, `rescreen.roles.mode`, `rescreen.manualMinInterval`, score bands for reopening, alarm thresholds. Decided defaults (Mai, #496): poll 15 minutes, sweep 7 days, `POSSIBLE_HIT` from score 70 opens a case, ageing alarm 2 working days, `RESTRICT` for sanctions and `SUSPEND` for conduct both enabled. Floors are values of the bank profile, validated at startup and on every change: a sweep never disabled and at most 31 days apart; `rescreen.enabled=false` refused; `minScore` not above the profile's ceiling; a `POSSIBLE_HIT` that opens a case cannot be turned off; the enabled actions cannot be emptied; `rescreen.roles.mode` not `SINGLE`; `rescreen.interimHold` not off for `TRUE_HIT`. **In M2 these values change only through the reviewed profile (GitOps) with the startup floors.** The settings maker-checker API (route `/api/v1/operator/screening/settings/proposals`, same rules and audit stream as a disposition, a `SETTINGS_CHANGED` audit row and a metric increment) is a later slice and ships with `SPLIT` before any bank pilot; the `customer_rescreen_settings_changed_total` metric ships in M2 and counts profile reloads that change a value. A lowered threshold that quietly stops cases from opening is the failure this prevents.
9. **A true hit places an interim hold; only maker-checker lifts it** (H5; Bảo confirmed). The mechanism ships in M2 on the hold ledger: when a run finds a `TRUE_HIT` (profile `rescreen.interimHold.minClass`, default `TRUE_HIT`; a `POSSIBLE_HIT` never places one), the service places a hold of kind `INTERIM` with actor type `SYSTEM` in the same transaction as the case, and an audit row says so. The party behaves as `restricted` from that moment, before any human acts. The interim hold is released only by an approved proposal: `RESTRICT` or `SUSPEND` converts it (release `INTERIM`, place the final hold, one transaction), `DISMISS` releases it. The four eyes are not weakened: placing a hold is the protective step, dropping it stays controlled. **It is on in both profiles, and in a bank profile it is a floor (it cannot be turned off for `TRUE_HIT`).** The risk is a false lock-out on a name-only match; it is bounded by a **shorter ageing alarm for the interim hold**, `rescreen.alarm.interimHoldAge`, default 1 working day (a profile value; the case alarm stays 2 working days), and by the dismissal path. The metric is `customer_screening_interim_hold_oldest_age_working_days`, owner Compliance.
10. **Fail closed, completely** (H4).
    - **A 200 is not proof of a clear.** For every page the run checks that the response holds exactly one result for each submitted `partyId` (none missing, none duplicated, none extra) and that each `status` is one of `CLEAR`, `POSSIBLE_HIT`, `TRUE_HIT`. The enum is open (D-107), so an unknown value is not read as `CLEAR`. Any missing, duplicate or unknown result fails the page: the page is retried (bounded, with backoff), the cursor does not move, and after `rescreen.pageMaxAttempts` the run goes to `STALLED` and the alarm below fires. The parties of a failed page are never marked screened.
    - **The watermark is what a completed run actually screened against.** `cus_rescreen_watermark (tenant_id, list_id, screened_version, run_id, completed_at)` is written only when a run reaches `COMPLETED`, from the `listVersions` **in the responses**, not from the poll or from the run start. If the versions in a response differ from those the run started with (the list moved during the run), the run records `versions_mixed`, the watermark for that list is **not** advanced to the new version, and another run is queued at once. A run that fails, stalls or is abandoned never advances any watermark. The next poll compares the live version to the watermark, so a failed run leaves the list marked as not yet screened.
    - **A failing poll does not skip anything.** The periodic sweep is its own schedule and runs whether or not `GET /screening/v1/lists` works. A poll failure increments a counter and the next poll retries; it never counts as "no change".
    - **Named signals, with an owner** (all Micrometer metrics, scraped like every service metric):

      | Signal | Alert when | Owner |
      |---|---|---|
      | `customer_rescreen_last_completed_run_age_seconds` | above sweep interval plus `rescreen.alarm.runGrace` (default 24 h) | Bank operations on-call; HORUS customer team in a managed service |
      | `customer_rescreen_list_unscreened_age_seconds` (age of the oldest list version above its watermark; 0 when none) | above `rescreen.alarm.listLag` (default 4 poll intervals, 60 minutes) | same |
      | `customer_rescreen_poll_consecutive_failures` | at or above 3 | same |
      | `customer_rescreen_runs_failed_total` and `customer_rescreen_run_stalled` | any increase, any `STALLED` | same |
      | `customer_screening_case_oldest_open_age_working_days` | at or above the ageing alarm (2 working days) | Compliance (the case owner) |
      | `customer_screening_interim_hold_oldest_age_working_days` | at or above `rescreen.alarm.interimHoldAge` (1 working day) | Compliance (the case owner) |
      | `customer_rescreen_settings_changed_total` | any increase (rule is a later slice; the metric ships in M2) | Compliance and the security officer |

      Working days use the tenant's calendar (profile). The alert rules ship in the Helm chart as a `PrometheusRule` with a runbook link. **M2 ships the rules for run age, list unscreened age, case age and interim hold age** (the stalled-run alarm too, since a stalled run is a failed fail-closed); the poll-failure and settings alert rules are a later slice, their metrics ship in M2.
11. **Audit is one append-only stream, enforced in the database** (M1). `cus_control_audit` gets one row for every event: case opened, case seen again, deduplicated, reopened; run started, page failed, run finished or stalled; manual run requested; proposal, approval, rejection; hold placed, released, converted; interim hold; settings proposed, approved, rejected; and, in a later slice, every read of a case or its list. Each row has `tenant_id`, `audit_id`, `actor` and `actor_type` (`OPERATOR`, `SYSTEM`), the subject (case, change, run), `run_id` and `list_versions` when they apply, `at`, a reason code, `prev_hash` and `hash` (a per-tenant hash chain over the row and the previous hash). Enforcement: a `BEFORE UPDATE OR DELETE` row trigger and a `BEFORE TRUNCATE` statement trigger raise an error, `UPDATE`, `DELETE` and `TRUNCATE` are revoked from the service role, and the table is owned by a separate role that the migration user does not use, so the owner of the migrations is covered too. **M2 keeps the table, the trigger, the grants and the separate owner role; the hash chain, the nightly export to write-once storage (object lock) and the verifier are a later slice** and ship before any bank pilot (ASVS level 3 intent). The `prev_hash` and `hash` columns exist in the M2 migration, nullable until the chain ships, so no rewrite is needed. The `customer.control-audit.v1` topic and its sink are also later; the database audit is the record in M2. Who reads it: the database role `customer_audit_reader` and the API role `audit-reader`; **no operator role has either**, so the people audited cannot read their own trail, and, once case-read audit ships, an operator's reads of cases are themselves audit rows.
12. **A closed case reopens when the risk rises** (M4, M5). In M2 a `DISMISSED` case is reopened by a later run when the entry version changed **or** the class rose (`POSSIBLE_HIT` to `TRUE_HIT`). Reopen when the score moves into a higher band (`rescreen.scoreBands`, default 70, 85, 95) and the **name-change trigger** are a later slice: a change of a party's name or identifier fingerprint will write a row in `cus_rescreen_pending` in the same transaction and a worker screens that party alone (trigger `PARTY_CHANGE`); until then the weekly sweep covers a rename. The uniqueness key stays `(tenant, party, list, entry, entry_version)` for open cases; a reopen writes an audit row with both scores. A new party is screened at onboarding (the existing onboarding screen); the onboarding result must record the list version it used. **Gap to confirm in the build**: if the onboarding screen does not store the list version, the first sweep is the only proof; the build issue lists it as an acceptance check.
13. **The screening adapter grows additively inside `/screening/v1`** (D-054): `GET /screening/v1/lists` and `POST /screening/v1/customer-screens`. The payment endpoint is untouched. The mock holds a list version and exposes `POST /control/list-update`. Data minimisation (L1): the request carries `partyId`, `fullName` and `identifierFingerprint` only; the ACL is called over mutual TLS or a service token with scope `screening:write`; request and response bodies are never logged, and the case API masks names in its logs.

### Component and boundaries

```mermaid
flowchart LR
  subgraph OPS["Operator zone"]
    OP["Operator<br/>compliance-maker / checker"]:::client
  end
  subgraph CUS["customer (System layer)"]
    CT["Operator controller<br/>OperatorSession"]:::host
    RS["Rescreen service<br/>run, cursor, lease"]:::host
    CS["Case and control service<br/>maker-checker, audit"]:::host
    DB[("cus_* tables<br/>party, hold, case, run,<br/>watermark, change, audit, outbox")]:::db
  end
  SCR["screening ACL<br/>lists, customer-screens"]:::external
  K["Kafka<br/>customer.controls.v1 (restricted ACL)<br/>customer.control-audit.v1 (audit sink only)"]:::external
  BFF["payments-bff<br/>no read of either topic"]:::host
  PP["payment-process<br/>pay-eligibility RECHECK"]:::engine
  PAY["payments<br/>order, proxy, hold checks"]:::host
  OP -- "1 propose / approve" --> CT
  CT --> CS
  RS -- "2 poll lists, screen pages" --> SCR
  RS --> CS
  CS --> DB
  DB -- "3 outbox" --> K
  PP -- "4 payment-facts" --> CT
  PAY -- "5 payment-facts" --> CT
  K -. "6 eligibility-changed.v1" .-> PP
  PAY -. "7 generic refusal only" .-> BFF
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef host fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef engine fill:#E0F2F1,stroke:#00796B,stroke-width:2px,color:#16231F
  classDef db fill:#FFF8E1,stroke:#F9A825,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
```

### Sequence: list update to restricted customer

```mermaid
sequenceDiagram
  autonumber
  participant SCH as customer scheduler
  participant SCR as screening ACL
  participant CUS as customer
  participant DB as customer DB
  participant OPM as operator (maker)
  participant OPC as operator (checker)
  participant K as Kafka
  participant PP as payment-process
  SCH->>SCR: GET /screening/v1/lists
  SCR-->>SCH: OFAC_SDN v2026.12.15 (above watermark)
  rect rgb(255, 248, 225)
    SCH->>DB: insert run (run_id, list_versions), take lease
  end
  loop each page of 100 parties, no lock held
    SCH->>DB: read page after cursor
    SCH->>SCR: POST /screening/v1/customer-screens (Idempotency-Key run:party)
    SCR-->>SCH: results (one per party, known status, else retry page)
    rect rgb(255, 248, 225)
      SCH->>DB: case + interim hold on TRUE_HIT + counters + cursor (one tx)
    end
  end
  rect rgb(255, 248, 225)
    SCH->>DB: run COMPLETED, watermark = versions from the responses
  end
  OPM->>CUS: POST cases/{id}/proposals RESTRICT (Idempotency-Key)
  rect rgb(255, 248, 225)
    CUS->>DB: control_change PENDING (case_version, hash) + audit PROPOSED
  end
  OPC->>CUS: POST proposals/{id}/approve
  rect rgb(255, 248, 225)
    CUS->>DB: lock proposal, case, party; re-read case_version; hold placed; projection recomputed; audit APPROVED; outbox eligibility-changed (minimal) + control-audit
  end
  DB-->>K: outbox relay publishes
  PP->>CUS: next payment start: payment-facts restricted = true
  PP-->>PP: refuse ACCOUNT_RESTRICTED (service-internal; the BFF shows generic wording)
```

### State of a case

```mermaid
stateDiagram-v2
  [*] --> OPEN: run finds a hit
  OPEN --> OPEN: later run sees same match (last_seen_run_id)
  OPEN --> PROPOSED: maker proposes RESTRICT, SUSPEND or DISMISS
  PROPOSED --> OPEN: checker rejects
  PROPOSED --> RESTRICTED: checker approves RESTRICT or SUSPEND
  PROPOSED --> DISMISSED: checker approves DISMISS
  RESTRICTED --> LIFT_PROPOSED: maker proposes LIFT
  LIFT_PROPOSED --> RESTRICTED: checker rejects
  LIFT_PROPOSED --> CLOSED: checker approves LIFT (releases this case's hold only)
  DISMISSED --> OPEN: later run: entry version changed, class rose or score band rose
  DISMISSED --> [*]
  CLOSED --> [*]
```

A `TRUE_HIT` places the interim hold when the case opens (decision 9); `RESTRICT`, `SUSPEND` and `DISMISS` approval convert or release it. A dismissed case reopens when the entry version changed, the class rose from `POSSIBLE_HIT` to `TRUE_HIT`, or the score moved into a higher band (decision 12), so an operator is not asked the same question every day but never misses a worse answer.

```mermaid
stateDiagram-v2
  [*] --> ACTIVE: source places hold (interim, restrict or suspend)
  ACTIVE --> ACTIVE: interim converted to the final hold
  ACTIVE --> RELEASED: source releases its own hold (approved LIFT or DISMISS)
  RELEASED --> [*]
```

The party is restricted while any hold is `ACTIVE`. Releasing one hold recomputes the projection from the rest.

## Contract sketch

OpenAPI, `services/customer/api/openapi.yaml` (additive; the `payment-facts` schema is unchanged). All paths are under the operator guard; money is not involved.

```yaml
/api/v1/operator/screening/cases:
  get:   {operationId: listScreeningCases, parameters: [status, partyId, runId, cursor], responses: {'200': CaseList}}
/api/v1/operator/screening/cases/{caseId}:
  get:   {operationId: getScreeningCase, responses: {'200': Case, '404': Problem}}
/api/v1/operator/screening/cases/{caseId}/proposals:
  post:  # maker
    operationId: proposeCaseDisposition
    parameters: [{$ref: IdempotencyKey}]
    requestBody: {action: {enum: [RESTRICT, SUSPEND, DISMISS, LIFT], x-extensible-enum: true}, reason: string (required, max 500)}
    responses: {'201': Proposal, '409': CASE_NOT_OPEN | PROPOSAL_ALREADY_PENDING, '422': ACTION_NOT_ENABLED}
/api/v1/operator/screening/proposals/{proposalId}/approve:
  post:  # checker; 403 MAKER_CANNOT_APPROVE; 409 PROPOSAL_NOT_PENDING; 200 Proposal (applied)
/api/v1/operator/screening/proposals/{proposalId}/reject:
  post:  # checker; body {reason}; 200 Proposal
/api/v1/operator/screening/runs:
  get:   {operationId: listRescreenRuns}       # run_id, trigger, listVersions, status, screened, hits
  post:  {operationId: startRescreenRun}       # MANUAL; maker-checker not needed, it only reads; audited; 202 Run
/api/v1/operator/screening/runs/{runId}:
  get:   {operationId: getRescreenRun}
/api/v1/operator/screening/settings/proposals:
  post:  {operationId: proposeScreeningSettings}   # maker; same approve and reject routes as dispositions
```

`startRescreenRun` is limited (L2): one active manual run per tenant, a minimum gap of `rescreen.manualMinInterval` (default 5 minutes), `429 RATE_LIMITED` with `Retry-After` otherwise, and every call is an audit row. Error codes added: `CASE_CHANGED`, `RATE_LIMITED`, `SETTINGS_FLOOR_VIOLATED`. Approve and reject require `Idempotency-Key` as well as propose. On a pending proposal the case API shows `caseVersion`, which the proposal is bound to.

`Case` fields: `caseId`, `partyId`, `status`, `matchedList`, `entryId`, `score` (integer), `runId`, `listVersions` (map list to version), `openedAt`, `lastSeenRunId`, `proposal`. Reads are unmasked only for the operator role. `partyId` is the key; the case API returns `fullName` and match detail only to the operator who needs them, every response is `Cache-Control: no-store` (L3), names are masked in logs and in any export, and each read is an audit row. Error codes follow RFC 9457 with `x-horus-error-codes`.

Screening adapter, additive in `libs/adapter-sdk/api/screening-adapter.yaml`:

```yaml
/screening/v1/lists:
  get: {operationId: listScreeningLists, scope: screening:read,
        responses: {'200': {lists: [{listId, version, publishedAt}]}}}
/screening/v1/customer-screens:
  post: {operationId: screenCustomers, scope: screening:write, parameters: [IdempotencyKey],
         requestBody: {runId, parties: [{partyId, fullName, identifierFingerprint?}]},   # at most 100
         responses: {'200': {listVersions: {...}, results: [{partyId, status: CLEAR|POSSIBLE_HIT|TRUE_HIT,
                     matchedList, entryId, entryVersion, score}]},
                     '503': SCREENING_UNAVAILABLE}}
```

The run never clears a customer on `503`, and never on a `200` that is incomplete: a missing, duplicated or unknown-status result fails the page (decision 10). It pauses, keeps the cursor and retries; a run that cannot finish within `rescreen.runDeadline`, or a page that exceeds `rescreen.pageMaxAttempts`, goes `STALLED` and fires the alarm signals of decision 10. Never a silent partial pass. `listVersions` in the response is authoritative for the watermark.

AsyncAPI, `services/customer/api/asyncapi.yaml` (new file, CloudEvents envelope as in `services/iam/api/asyncapi.yaml`). Two topics, never the shared `customer.events.v1` (decision 7):

```yaml
# topic customer.controls.v1, key tenantId:partyId, ACL: payment-process and payments service accounts only
customer.eligibility-changed.v1:
  subject: partyId
  data: {partyId, restricted: boolean, status, version: integer, effectiveAt}   # nothing else
# topic customer.control-audit.v1, key tenantId:auditId, ACL: audit sink only
customer.control-audit.v1:
  data: {auditId, event, actor, actorType, subject, caseId?, proposalId?, makerId?, checkerId?, runId?,
         listVersions?, reasonCode?, at, hash}
```

The first event is the minimal fact. It carries no reason, case, proposal, maker, checker, hold kind, list, score or entry, and it does not say why a party is restricted. A contract test fails the build if a deny-listed field appears (decision 7). It is additive and registered with `FULL_TRANSITIVE` (D-055). The second is the audit stream and stays internal.

Data (Flyway `V8__rescreening.sql`, every table leads with `tenant_id`; DDL only sketched):

```sql
cus_rescreen_run      (tenant_id, run_id PK, trigger, list_versions jsonb, versions_mixed bool, status,
                       cursor text, screened bigint, hits int, attempts int, started_at, finished_at,
                       lease_until, lease_owner)
cus_rescreen_watermark(tenant_id, list_id, screened_version, run_id, completed_at, PRIMARY KEY (tenant_id, list_id))
cus_rescreen_pending  (tenant_id, party_id, reason, queued_at)             -- name or identifier change
cus_screening_case    (tenant_id, case_id PK, party_id, list_id, entry_id, entry_version, status,
                       score int, class, run_id, list_versions jsonb, last_seen_run_id, version bigint,
                       opened_at,
                       UNIQUE (tenant_id, party_id, list_id, entry_id, entry_version) WHERE status <> 'CLOSED')
cus_party_hold        (tenant_id, hold_id PK, party_id, kind, source_type, source_id, status,
                       placed_by, placed_at, released_by, released_at)       -- ACTIVE rows drive the projection
cus_control_change    (tenant_id, change_id PK, case_id, case_version, party_id, action, reason, content_hash,
                       status, maker_id, checker_id, proposed_at, decided_at, UNIQUE pending per case)
cus_control_audit     (append-only: tenant_id, audit_id, actor, actor_type, event, subject_type, subject_id,
                       run_id, list_versions jsonb, reason_code, at, before jsonb, after jsonb, prev_hash, hash)
```

`cus_party` gains one column, `lifecycle_status`; `restricted` and `status` stay as columns that `payment-facts` reads, but they are a projection of `cus_party_hold` and are written only by the hold service in the same transaction (one fact, one owner). The audit table is append-only by trigger and grant (decision 11).

## Numbers

Assumptions, to be replaced with measurements in the M2 test: 1,000,000 parties in a tenant, page of 100, ACL p99 500 ms, 4 workers, hit rate 0.05 % (500 cases per full sweep, mostly the same entries again).

- Throughput: 100 / 0.5 s = 200 parties/s per worker, 800/s with 4, so a full sweep is about 1,250 s (21 minutes). At 10x (10,000,000) it is 3.5 hours: the answer is a delta screen (new entries only) in the adapter, not more workers, which is why `entryVersion` is in the contract.
- Database: reads are keyset pages on `(tenant_id, party_id)`, an index scan, about 10,000 page reads per sweep. Writes are hits only: 500 cases and a counter update per page (10,000 small updates over 21 minutes, under 10 per second). Connections: one per worker in a short transaction, never held across the ACL call, so 4 workers need at most 4 pooled connections beside the request path.
- Lock contention: the lease row is the only hot row, updated once per page. No lock on `cus_party` during a run. The approval step locks one party row and one case row for a few milliseconds.
- Payment path cost: none added to `payment-process` start (it already reads the facts); `payments` adds one facts read per accepted order, about 5 ms at p99 on the in-cluster path. The RECHECK adds one read (the 18 remote steps per PayNow payment in `payment-process-design.md` become 19).
- Staleness: from approval commit to the first refused payment is the length of one in-flight facts call (no cache): below one second. From a `TRUE_HIT` to effect: the page commit that places the interim hold, so within one poll plus one sweep duration (15 minutes plus the 21-minute run at the assumptions above), with no human wait.
- Window before approval, without the interim hold: up to the ageing alarm, 2 working days (over a weekend, up to about 4 calendar days). With the interim hold on in both profiles (decision 9, Bảo) this window exists only for a `POSSIBLE_HIT`, which opens a case but places no hold, and is bounded by the 2 working day case alarm.
- Audit and holds: about 5 audit rows per case lifecycle plus 1 per page (10,000 rows per sweep) and 1 per run event; the hash chain makes the audit insert a serial point per tenant, at under 50 rows per second in a sweep, well below one writer's limit. The party lock in an approval is held for a few milliseconds and serialises two approvals on one party, as intended.
- Residual windows, assumptions to measure in the M2 test: RECHECK to hub hand-off about 1 s at p99 [ASSUMPTION], so a hold placed in that second is not seen; once the hub answers `ACCP` the order is not reversed by this design; the cut-off is the hold's commit time.

## Scope: M2 and later

**M2 slice (the exit gate), re-cut** from An's trim list and Bảo's must-have and can-wait lists. M2 must have:

- the poll and the scheduled sweep, resumable, with `run_id`, list versions, the page completeness check and the watermark, failing closed;
- case handling and the hold ledger with its projection;
- the interim hold, with the shorter ageing alarm;
- bound and locked maker-checker proposals for `RESTRICT`, `SUSPEND`, `DISMISS` and `LIFT`, with `Idempotency-Key`, and the `rescreen.roles.mode` switch;
- operator authentication: the `customer-operator` client with PKCE, the `compliance-operator` role (and `SPLIT` roles), `OperatorSession` in `horus-commons`, deny-by-default properties, seeded users in the demo realm only, and the negative tests in `customer`, `payments` and `tools/smoke.sh`, run against a real Keycloak token;
- the `payments` check and the `payment-process` RECHECK, including standing and future-dated orders, one test per scheduled path;
- the minimal event `customer.eligibility-changed.v1` on `customer.controls.v1` with its ACL, and the deny-list contract test;
- the append-only audit table with trigger, revoked grants and separate owner role;
- the ageing alarms (run age, list unscreened age, case age, interim hold age, stalled run), with all metrics;
- the generic refusal mapping in the BFF with its byte-identical contract test;
- the two screening ACL endpoints and the mock's list-update control.

Operators work through the API only (D-101).

**Later slice, each its own issue** (An's list, Bảo's can-wait list and the earlier deferrals): the hash chain, the nightly write-once export and the verifier (before any bank pilot); the `customer.control-audit.v1` topic and sink; the settings maker-checker API (before any bank pilot, with `SPLIT`); the manual `startRescreenRun` endpoint with its rate limit; the name-change trigger; reopen on a score-band rise; audit of case reads; the poll-failure and settings alert rules; `acr` (MFA) enforcement (before any bank pilot); proactive cancel of in-flight orders by event; a core lien or freeze through `core-acl` and the enforcement of the inbound hold on it; provider push trigger; delta screening by entry version; date of birth and identifier matching, joint holders and related parties; PEP and adverse-media lists; case screen in the M5 back office; four-eyes escalation for aged cases; STR hand-off; sampling and model validation; per-tenant retention rules for cases.

Decided for M2, each with its reason (H5; Bảo's answers recorded):

| Item | M2 | Reason and, if out, who owns it |
|---|---|---|
| Window before approval | In: interim hold on a `TRUE_HIT` (on in both profiles, a floor for bank profiles), the 2 working day case alarm and the 1 working day interim hold alarm | A hit must not leave the customer fully active for two people's time; the hold is the protective step |
| Recall: cut-off | The hold's commit time | A single, testable instant |
| Recall: orders not yet released to the rail | In, by hand: compliance cancels through the hub | Automatic cancel by event is later; Tiến plans |
| Recall: orders at `ACCP` or later | Out: not reversed, compliance reviews | Recall belongs to the hub (ADR-0008, `cancel`); residual risk (2) |
| Standing and future-dated orders | In: must pass the RECHECK | Each scheduled path named and tested; a path without the RECHECK blocks the M2 exit |
| Inbound credits | Documented: accept and hold, no auto-reject or return, no notice to customer or sender | Enforcement waits for the bank's core lien; residual risk (5) |
| `DISMISS` and `LIFT` roles | Demo `SINGLE`; bank profile default and floor `SPLIT`; switch in M2 | Residual risk (6), demo only |
| RECHECK and hand-off are not atomic | Out, residual window (about 1 s p99, to measure) | Closing it needs the hub to check at acceptance; a hub or bank matter |
| Cards, loans, other channels | Out of scope for M2 | The platform has no such service; each needs its own check when it exists. Owner Bảo |
| Any future cache of `payment-facts` | Not allowed without invalidation and a maximum age | Rule in decision 7 |

**Is a demo-only list-update trigger enough for M2? No, with one small exception.** The control is "re-screen when a list is updated, and periodically". If the demo calls an endpoint that starts a run, the demo shows a run, not the control: nothing would prove the poll, the version comparison or the schedule. The cheap version that is honest: the real poll and the real schedule ship in M2 (a poll is a few dozen lines and a lease), and the demo moves the *list version in the mock* (`POST /control/list-update`) and shortens the poll interval through the profile. What may wait is the provider push, since the poll covers it with a delay. A manual `startRescreenRun` also ships, as the operator's emergency button.

M2 demo path (extends the scripted run): add a customer with a name that the mock treats as a hit; bump the list version; wait one poll; list the case; maker proposes RESTRICT; the same maker is refused approval; the checker approves; the next transfer is refused with the generic payment-not-possible wording; the audit stream shows maker, checker, run id and list versions, and the `customer.eligibility-changed.v1` event shows none of them. A second step shows that lifting one of two holds leaves the party restricted.

## Consequences

- The D-110 sentence "under ongoing monitoring" becomes true. Until this ships, the exemption is a risk accepted without its control: `THREAT-MODEL.md` R-02 records it and closes when this is built.
- `customer` gains a module and a second consumer of the screening ACL. The ACL contract grows additively; any bank screening gateway must implement the two endpoints or run with `rescreen.enabled=false`, which the profile validator refuses for a bank profile (the floor).
- Moving `OperatorSession` to `horus-commons` touches `payments` (a package change and a test). Behaviour is unchanged and is covered by `KillSwitchApiTest`.
- Name-only matching (the party holds `full_name` and an identifier fingerprint, no date of birth) will produce false positives. Operators dismiss them. The match quality is the provider's concern; the design keeps the case and the dismissal audited so the bank can show its work.
- A restricted customer sees the generic refusal and cannot learn why (no tipping-off). Customer support must not be given the case detail; the case API is the only place it appears, and no customer-facing consumer may read either topic.
- `payments` is touched by the `OperatorProperties` change (explicit values, no default) as well as the package move.
- The full customer base (names, fingerprints) leaves `customer` for the screening ACL on every sweep (L1). Minimisation and transport rules are in decision 13; the ACL is the only recipient.
- R-02 stays open after the build until the negative tests of decisions 6 to 10 pass and the product owner accepts the residual windows in writing.

## Build estimate

In AI days (measured throughput of the team, not human weeks); Tiến confirms. The full design as first revised was about 9 AI days. An's trim list moves about 2 days to the later slice (hash chain and export, audit topic, settings API, manual run, name-change trigger, band reopen, case-read audit, two alert rules, `acr` enforcement); the standing and future-dated RECHECK tests, the shorter interim alarm and the roles-mode validator add about 0.5. **The M2 slice is about 7 AI days** (range 6.5 to 7.5), in three slices that can run in this order:

| Slice | Content | AI days |
|---|---|---|
| 1 | Hold ledger and projection, case, maker-checker with binding and locks, `rescreen.roles.mode`, interim hold, audit table with trigger and grants, `V8` migration, concurrency and LIFT tests | 2.5 |
| 2 | Run, completeness check, watermark, poll and sweep, screening ACL endpoints and mock, metrics and the four `PrometheusRule` alarms | 2 |
| 3 | `customer-operator` client and realm, `OperatorSession` move and negative tests in both services, minimal event with ACL and deny-list test, BFF generic mapping test, `payments` and RECHECK reaction including each scheduled path, smoke and demo script | 2.5 |

The later slice is about 2 to 3 AI days, and about 1 to 1.5 of it (hash chain and export, settings API with `SPLIT`, `acr` enforcement) is a gate before any bank pilot. M2 grows by about 7 days against the first draft's 5, a gate for the M2 exit.

### Acceptance criteria from the security review (An, build-time checks)

1. The `azp` and role tests run against a real Keycloak token, not a mocked JWT.
2. Every scheduled and standing-order path is named and has a RECHECK test; a path without one is a finding.
3. The interim hold is on for `TRUE_HIT` in both profiles, and a bank profile refuses to start with it off.
4. A bank profile refuses `rescreen.roles.mode = SINGLE`, a basic `operator.stepUpAcr`, and the seeded users.
5. The maker and checker are different people and the service, not the controller, refuses self-approval; two simultaneous approvals apply exactly once (two-thread test).
6. The audit table refuses `UPDATE`, `DELETE` and `TRUNCATE` from the service role and from the migration user (test per statement).
7. Both events pass the deny-list contract test; no customer-facing consumer can read either topic (ArchUnit and ACL check).
8. A page with a missing, duplicated, extra or unknown-status result fails the page, never advances the cursor, and never advances the watermark; a run that saw mixed list versions queues another run (named tests).
9. A sanctions LIFT leaves a conduct hold and a fraud `SUSPEND` in place; releasing the last hold restores `lifecycle_status`; `LEGACY` holds survive the migration.
10. The BFF response for a restricted party is byte-identical in shape to another eligibility refusal and contains none of `RESTRICT`, `SANCTION`, `COMPLIANCE`, `case`.
11. Cross-tenant access to a case, proposal or run returns `404`; every `/api/v1/operator/**` route has `@PreAuthorize` (ArchUnit).
12. The onboarding screen's list version is recorded, or the gap is raised as a finding.

## Decisions needed

Decided and recorded here: poll 15 minutes, sweep 7 days, `POSSIBLE_HIT` from score 70 opens a case, ageing alarm 2 working days, `RESTRICT` for sanctions and `SUSPEND` for conduct (Mai, #496); no core freeze in M2, the wording is "channel restriction" (Mai); the interim hold on a `TRUE_HIT`, on in both profiles and a floor for bank profiles, with a 1 working day alarm; inbound credits accepted and held, documented, enforced when the bank's core lien exists; the recall rule (cut-off at the hold's commit time, unreleased orders cancelled through the hub by hand in M2, `ACCP` or later not reversed and reviewed by compliance, standing and future-dated orders pass the RECHECK in M2); `DISMISS` and `LIFT` `SINGLE` for the demo and `SPLIT` as the bank default and floor, with the switch in M2 (Bảo). Security review approved (An, review 6347304607).

For Luong (product owner), the only items open:

1. Accept B (`customer` owns it) over a new `compliance` service for M2, with the later extraction named.
2. Confirm that M2 does not exit without this built (the M2 slice, about 7 AI days), and that the demo moves the mock list version rather than calling a start endpoint.
3. Accept in writing, for bank profiles, residual risk (6) of `THREAT-MODEL.md` R-02 (one role in the demo; `SPLIT` is the bank floor), together with the other residual windows when the build lands.
