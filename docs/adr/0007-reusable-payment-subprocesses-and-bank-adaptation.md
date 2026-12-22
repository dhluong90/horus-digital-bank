# ADR-0007: Reusable payment subprocesses, plug-in rails and methods, and bank profiles

- Status: Proposed; amended by [ADR-0008](0008-channel-stops-at-payment-hub.md) (D-076, 8 Dec 2026): rails are no longer plug-ins of the digital bank; `pay-route-and-execute-v1` and `pay-rail-fast-v1` give way to one hub submission stage; `pay-posting-v1` and `pay-core-sync-v1` are under review with the Ledger; the inbound families shrink to applying hub events; the mandatory stages are the earmark stage and the hub submission stage. Sections below that describe rail adapters, rail plug-ins and posting are kept as history. It refines ADR-0003 (how the stage subprocesses are composed, versioned and varied) and puts into practice the product owner decision of 28 Nov 2026: reusable subprocesses, loosely coupled components, and plug-and-play payment types, methods and rails. Further refined by [ADR-0009](0009-one-payment-order-variation-by-configuration.md) (D-084, 9 Dec 2026): one Payment Order request for every method; `paymentTypes` name their creditor kinds, service level and plug-in `methods` (proxy directory, QR decoder, biller directory, FX quote provider); the mandatory stages checked by `apply-profile.sh` are `pay-funds-reservation-v1` and `pay-hub-submit-v1`; the profile schema is `profiles/schema/profile.schema.yaml`.
- Date: 2026-11-28
- Deciders: product owner (decides), architecture (proposes)
- Scope: `process/payment-process` (all BPMN definitions and rule sets), `services/payments`, `services/ledger`, `services/customer`, `services/iam`, `adapters/rail-*`, `libs/adapter-sdk`, and the new `profiles/` folder
- Detail: [payment-process-design.md](../architecture/payment-process-design.md)

## Context
The product owner approved the POC and started the MVP on 28 Nov 2026. He gave three directions, all decided on 28 Nov 2026:

1. Design the technical process with subprocesses so the parts can be reused.
2. Keep the components loosely coupled, so the product adapts to a different bank by configuration.
3. Make it plug-and-play. Payment types and methods must combine freely, and the connection points between them must deploy on their own.

On the same day he accepted every MVP recommendation of the payment process review: 23 MVP-must gaps (G01 to G05, G07 to G11, G13, G15 to G21, G23 to G27), the eligibility stage E1 to E5 and the account validation checks V1 to V9. The review's decisions are accepted as follows:

- Third-party internal payees are in scope.
- The anti-scam duties are in the MVP.
- The ops floor sits in modules of `payments` and `ledger`: the `UNKNOWN` state, hold expiry, four-eyes repair and minimal reconciliation.
- During core close-of-business, a payment is rejected. The policy is configurable per tenant.
- A bill settles over FAST or on-us.
- Inbound PayNow and FAST credits are in, kept thin.
- Limits apply per payment type, with an atomic daily total.

ADR-0003 already says that the ten stages are "written once as reusable stage sub-processes" and that variation goes to the Rule Engine. It does not say four things:

- what the contract of a subprocess is;
- how a parent binds to a subprocess version;
- where a variation lives when a rule table is not enough;
- how a new rail or a new proxy type plugs in.

The POC's `payment-order.bpmn` is one flat definition. Each remote step in it is keyed on its engine job id.

### What the engine actually does (verified in `horus-Agentic-BPM` v1.0.0, the version this repository consumes)
| Area | Behaviour | Evidence |
|---|---|---|
| Variable mapping | Only named variables cross the call: `<horus:input name value>` going in, `<horus:output name from>` coming out. `horus:in` (pass everything) is refused at deploy time. If the child never sets a declared output, the parent step raises the incident `OUTPUT_VARIABLE_MISSING`. | `CallActivityBehavior.java`, `SubsetBpmnReader.java` (`CALL_INPUT_ALL_REFUSED`) |
| Version binding | `calledElement` is a static key matching `^[a-z][a-z0-9]*(-[a-z0-9]+)*$`. With no `horus:calledVersion`, the call uses the version effective now in the parent's tenant. `horus:calledVersion` pins a literal integer. Approving a newer version retires the older active ones. A pin to a retired version then fails with the incident `NO_EFFECTIVE_VERSION`. | `ProcessServices.startChild`, `DefinitionService.requestApproval`, test `PRE_211_a_pinned_version_is_used_even_when_a_later_one_is_effective_and_a_retired_one_raises_an_incident` |
| Tenancy and depth | The child is looked up and started only in the parent's tenant. Calls can nest five levels deep by default (`MAX_CALL_DEPTH = 5`). | `PRE_214_a_child_is_looked_up_only_in_the_parents_tenant`, `EngineDefaults` |
| Transactions | The child starts inside the parent's transaction and runs to its first wait state. The parent resumes through a `CALL_RESULT` job that fires in a transaction of its own. | `startChild`, `scheduleCallResult`, `fireCallResult` |
| Errors | A child that ends `FAILED` or `CANCELLED` fails the call step with the generic code `CHILD_FAILED` or `CHILD_CANCELLED`. An error boundary on the call can catch that code. A BPMN error thrown inside the child that the child does not catch does **not** reach the parent. It raises an `UNHANDLED` incident inside the child, and the parent keeps waiting. | `CallActivityBehavior.trigger`, `ThrowEventBehaviors.ErrorEnd` |
| Escalation | An escalation that nothing in the child catches is only recorded. It never reaches the parent. | `ThrowEventBehaviors.EscalationEnd` |
| Compensation | A completed child is undone only by the call step's own `horus:compensate` handler, or by the handler of a compensation activity. That handler receives the child's outputs and its `childInstanceId`. The child's own compensation stack is never walked, and the compensation activity must be a handler, not a call activity. | `PRE_214_a_completed_child_is_undone_only_by_the_call_steps_own_handler`, `InvocationSupport.undoHandler` |
| Cockpit | Each child is its own instance with the business key `<parentKey>/<nodeId>`, plus `#n` on a retry. `InstanceSummary` has no parent id. The timeline shows `CHILD_STARTED`, `CHILD_COMPLETED` and `CHILD_ENDED` under the generic label "other", with no link to the child or back to the parent. | `InstanceSummary.java`, cockpit `instanceView.ts` `ENTRY_TYPES` |
| Latency | The job poller waits `poll-interval` (default `1s`) between polls after a poll that found nothing. Every call result and every remote step goes through a job. | `ProcessEngineProperties.Jobs` |

## Decision
Every payment family is one parent process built only from call activities to versioned subprocesses with a declared contract. A subprocess reports a business refusal as data (`outcome`, `reasonCode`) and never as an uncaught BPMN error. Each external dependency sits behind a port in the service that owns it.

A payment is described on three independent axes:

- **type**: what the customer does;
- **method**: how the payee is identified;
- **rail**: which scheme moves the money.

A rail or a method is a plug-in made of three parts: an adapter that implements the HORUS rail adapter API, one rail subprocess, and an entry in the bank profile. A bank is onboarded with a **bank profile**, a versioned configuration pack per tenant. The profile is applied through the owning services' APIs with maker-checker, and it changes no code in the parent process.

### D1. Composition
- **Families.** The release has two main outbound/inbound parents plus return handling: `payment-order` (single outbound credit transfer, including scheduled execution), `payment-inbound-credit`, and `payment-inbound-return` (handling inbound `pacs.004` returns and `camt.056`/`camt.029` recall settlements). `payment-order-batch` and `payment-order-mandate` stay deferred (ADR-0003). Outbound recall (the customer asks, an operator approves, the hub is asked) is, in M4, a service-owned case in `payments` and not a `payment-inbound-return` instance; ADR-0013 records why and when it moves.
- **Sixteen subprocesses**, keyed `pay-<name>-v<major>`:
  - `pay-eligibility-v1`
  - `pay-account-validation-v1`
  - `pay-anti-scam-v1`
  - `pay-limit-check-v1`
  - `pay-screening-v1`
  - `pay-authentication-v1`
  - `pay-funds-reservation-v1`
  - `pay-route-and-execute-v1` (the dispatcher)
  - two rail subprocesses: `pay-rail-onus-v1` and `pay-rail-fast-v1`. PayNow and bill payment are not rails: PayNow is a method resolved during validation and then sent over FAST or on-us, and a bill goes on-us or over FAST to the biller's collection account (see D3)
  - `pay-posting-v1`
  - `pay-core-sync-v1`
  - `pay-notify-v1`
  - `pay-compensation-v1`
  - `pay-unknown-outcome-v1`
  - `pay-repair-v1`

  The contract of each one (inputs, outputs, outcome codes, idempotency and where its variation lives) is in section 4 of the design document.
- **Order of the stages.** Eligibility, then validation, then anti-scam controls, then limits, then screening, then step-up, then the funds hold. The hold therefore comes last, after the customer has signed. Re-validation (V3, V5) calls `pay-account-validation-v1` a second time with `occurrence = 2` whenever the instance has waited.
- **Nesting depth** is at most 3: parent, dispatcher, rail. This leaves two levels of headroom under the engine limit.

### D2. Contract rules for every subprocess
1. **Inputs.** Only the declared inputs go in. Every subprocess receives the envelope `paymentId`, `uetr`, `tenantProfileVersion`, `paymentType`, `channel` and `occurrence`, plus its own inputs.
2. **Outputs.** Exactly one output goes back: `result = { outcome, reasonCode, decisions[], facts }`. `decisions` lists the rule set, version and rule id of every decision taken. Business refusals are outcome values. The parent routes on `result.outcome`, and every gateway after a call has a default flow to `pay-repair-v1`, so an unknown outcome never gets lost.
3. **BPMN errors.** A subprocess raises no BPMN error to its parent, because the engine does not propagate one (engine gap EG-1). Technical failure stays an incident in the child, where the cockpit shows it. The parent does not wait on it for ever: every call activity has an interrupting timer boundary (`stageTimeouts` in the profile, default 60 s) that routes to `pay-repair-v1`, and a late result from the child is dropped. A child that ends `FAILED` reaches the parent as `CHILD_FAILED`, and an error boundary on the call routes it to `pay-repair-v1`. The refusal codes are reserved now as BPMN error codes. When EG-1 is fixed they can become thrown errors without changing the contract.
4. **Idempotency.** Every remote step uses a deterministic key `{paymentId}:{subprocess}:{step}:{occurrence}`, never the engine job id. `occurrence` is an attempt counter per subprocess in the case. A crash or redelivery keeps it (the key replays). The parent advances it for a deliberate second call, and `pay-repair-v1` advances it with `RETRY_STAGE`, so a repair retry is a new attempt with a new key. A rail retry sends `{uetr}-{railAttempt}` as the scheme message id and never changes the `uetr`. A retried child is a new instance with new job ids, so a job-id key would place a second hold. The POC's job-id keys move to this scheme.
5. **Reservations.** Every reservation is returned in `result.facts` (`limitReservationId`, `holdId`). The parent builds its `reservations` input with a local step `build-reservations` from the persisted stage outputs when it calls compensation or repair: the engine does not build a map in a call input, and a path to an unset id fails the call (spike W80). Only `pay-compensation-v1` undoes them. Release also works by the originating key, because a child can crash after the ledger call and before its result. A hold expiry sweep (ledger) and a counter reservation expiry sweep (`payments`) are the last defence.
6. **Waiting.** A message catch is armed on a branch forked in the same transaction as the send, so an immediate answer is never lost. A timer ends in an authoritative read (status enquiry, order, sync status), never in failure. The engine keeps no message that finds no waiting catch (spike W79), so the catch is never placed after the send in sequence; the poll loop on the authoritative read is a verified second line (design document section 3.4).
7. **Ownership.** `payments` owns and serves the order state. The process keeps `stage`, `attempts` and `reservations`, and reads the order status through from `payments`.
8. **Overrides.** An override shares the base key, so a base upgrade retires it (EG-3). A base release is never deployed alone into a tenant that has an override of that key: the rebased override is deployed instead, and CI fails a release while an override has a stale `baseVersion`.
9. **Stage and feature toggles (`SKIPPED` contract).** Every call activity passes `stageEnabled` (resolved from `stages.<subprocess>.enabled`, `paymentTypes.<type>.disabledStages`, or `pay-stage-plan` in the tenant profile). Every toggleable stage subprocess begins with an entry gateway on `stageEnabled`: when `false`, it returns `result = { outcome: "SKIPPED", reasonCode: "STAGE_DISABLED", decisions: [], facts: {} }` immediately with zero downstream HTTP calls. Parent gateways after toggleable stages accept `SKIPPED` on the forward path (`ELIGIBLE | SKIPPED`, `VALID | SKIPPED`, `ALLOWED | SKIPPED`, `WITHIN_LIMIT | SKIPPED`, `CLEAR | SKIPPED`, `NOT_REQUIRED | SKIPPED`, `CONFIRMED | SKIPPED`, `SENT | SKIPPED`). `tools/apply-profile.sh --check` refuses disabling mandatory money-safety stages (`pay-funds-reservation-v1`, `pay-route-and-execute-v1`, `pay-posting-v1`) in non-test profiles while allowing any bank to disable or adapt optional stages (`pay-eligibility-v1`, `pay-anti-scam-v1`, `pay-limit-check-v1`, `pay-screening-v1`, `pay-authentication-v1`, `pay-core-sync-v1`, `pay-notify-v1`) and sub-features (`duplicateCheck`, `coolingOff`, `scamSignals`, `moneyLock`, `standInCob`, `amlMonitoringFeed`, `inboundReturns`, `recalls`).

### D3. Three axes and the plug-in contract
- **Type** (internal, P2P, bill, inbound) is a payment-type record in `payments` (ADR-0003). It names its family parent, its allowed methods and its rule rows.
- **Method** (account number, PayNow mobile, NRIC or FIN, UEN, SGQR; later VietQR and DuitNow) says how the creditor is identified. A method resolves to a canonical creditor through `ProxyDirectoryPort` in `payments`, with one adapter per directory. Each directory adapter runs inside the rail adapter service that connects to that directory's scheme network: PayNow CAS in `rail-fast`, NAPAS in a future `rail-napas`. QR payloads are decoded by the same adapter (`POST /rail/v1/qr-decodes`).
- **Rail** (on-us, FAST, PayNow over FAST; later GIRO, MEPS+, PayNow–PromptPay, DuitNow, UPI, NAPAS) is chosen per payment by the rule set `pay-rail-selection`. The rule reads the type, method, amount, currency, destination, rail availability and cut-off, and returns an ordered list of rails as the fallback order. The **rail capability registry** (`pay_rail_capability` in `payments`, with a read model in `payment-process`) holds what each rail can do per tenant: enabled flag, currencies, minimum and maximum amount, hours calendar, name enquiry, status enquiry, returns, timeout and adapter endpoint. A fallback rail is tried only while nothing has been sent; after `SENT` or `UNKNOWN` the rail is never switched.
- **Canonical model.** One canonical `PaymentInstruction` based on pain.001 and pacs.008, defined once in `libs/adapter-sdk/api/rail-adapter.yaml`. Rails translate to their scheme only at their own edge (AP-23).
- **Plug-in contract.** A new rail or method is a rail adapter (a service, or a module of its rail family's service, that implements `/rail/v1` with its ISO 20022 mapping and passes the rail adapter test kit), plus one rail subprocess `pay-rail-<code>-v1` whose contract is fixed, plus a bank profile entry (capability record, feature flags and rule rows). The parent processes, the BFFs, `payments` code and the other rails do not change. The one connection point that does change is the dispatcher `pay-route-and-execute-v1`. The profile tool **generates** it per tenant from the enabled rails and deploys it through maker-checker, because the engine has no dynamic `calledElement` (EG-6).
- **Deployment.** Each rail family is a separate adapter service: `rail-fast` now, and later `rail-giro`, `rail-meps`, `rail-napas` and `rail-xb-<link>`. A method that rides an existing scheme network is a module of that scheme's adapter. PayNow is a module of `rail-fast`, PayNow–PromptPay a module of `rail-xb`. This confirms D-035 ("one adapter per rail family"). A rail is switched on per tenant through `rails.<code>.enabled` in the bank profile.

### D4. Where variation lives (in order of preference)
1. **A Rule Engine decision table** holds a value, threshold or code that differs: limits, caps, cool-off windows, step-up triggers, timeouts, allowed products, rail order, reason-code wording. This is the default.
2. **A subprocess choice made by a business rule** handles a known variation point with different step sequences: the rail. The choice happens inside the dispatcher, with one static call per rail behind a gateway on `route.rails[i]`.
3. **A separate subprocess version deployed in the bank's tenant** is for a bank that needs a step to behave differently, for example a call-back before release. It has the same key and contract, is deployed through maker-checker and must pass the subprocess contract tests.
4. **A separate parent family** is for a different shape: inbound credits, and later batch and mandate.

Code changes are allowed only in adapters. Each bank-specific item goes in one of these four places.

### D5. Versioning
- Parents call subprocesses with no `horus:calledVersion` (the latest effective version in the tenant). The major version is part of the key.
- Additive changes ship as new versions of the same key: an input with a default, a new field in `facts`, or a new rule row. Running children finish on the version they started with.
- A breaking change gets a new key `pay-<name>-v2` and a new parent version that calls it. The `-v1` key stays effective until no running parent calls it.
- Pinning by `horus:calledVersion` is not used, because approving a newer version retires the pinned one (EG-3).
- The payment-type record keeps `process_key` and no longer pins `process_version`, for the same reason (overview section 3.3 is amended).

### D6. Ports and the bank profile
- **Ports.** Every external dependency is a port in the service that owns it, with adapters selected per tenant:

  | Port | Owning service | Adapters |
  |---|---|---|
  | `CorePort` | `ledger` (ADR-0004) | mock core, then `core-<family>` |
  | `RailPort` | `payments` | one HTTP client per rail adapter service |
  | `ProxyDirectoryPort` | `payments` | through the rail adapters |
  | `ScreeningPort` (sanctions) | `payment-process` | HORUS screening adapter API `/screening/v1`, mock first |
  | `FraudPort` | `payment-process` | HORUS fraud adapter API `/fraud/v1` (mock mule-list first) plus Rule Engine `pay-scam-signals` |
  | `NotificationPort` | `customer` (alerts module) | Web Push stays in `payments-bff`; SMS and email through `/notify/v1`, mock first |
  | `PartySourcePort` | `customer` | local party data or the core customer file |
  | `BillerDirectoryPort` | `payments` | local records with maker-checker, or an aggregator later |

  Service tasks reach services only through their APIs or events. No service reads another service's database.
- **Bank profile.** `profiles/<tenant>/profile.yaml` plus rule-row and BPMN-override folders, versioned in git and applied by `tools/apply-profile.sh` through the owning services' APIs with maker-checker. It is a source bundle, not a runtime store: each fact keeps one owner at run time. It holds:
  - market, currency, timezone and calendar;
  - enabled payment types, methods and rails, with rail capabilities;
  - stage enablement toggles (`stages.<subprocess>.enabled`, per-type `disabledStages`) and feature switches (`features`: `duplicateCheck`, `coolingOff`, `scamSignals`, `moneyLock`, `standInCob`, `amlMonitoringFeed`, `inboundReturns`, `recalls`);
  - child-instance history level (`audit` vs `full`) and retention settings;
  - rule rows for the payment rule sets (design document section 6.3);
  - limits and caps;
  - cut-offs and the core close-of-business policy (`REJECT` or `STAND_IN` with `standInLimit`);
  - hold expiry;
  - rail timeouts and status enquiry retries;
  - the repair SLA;
  - stage timeouts, the counter reservation TTL and the core-sync poll interval;
  - error-code mapping (`pay-reason-mapping`);
  - adapter selection per port;
  - the ledger's GL mapping;
  - optional subprocess overrides (D4 item 3).

  The profile version is written on every case for audit.

## Options considered
1. **Parent of call activities, outcomes as data, rail and method plug-ins, bank profile applied through APIs (chosen).**
   - Pros: each stage is written and tested once. A second bank is a profile and no code. A new rail is one adapter, one subprocess and one profile entry. Every child is visible in the cockpit as its own instance. Optional stages and features toggle via `stageEnabled` / `SKIPPED` with zero parent BPMN changes.
   - Cons: about 13 instances per payment instead of 1; a job hop per call; contract discipline is needed, enforced by lint rules and contract tests; the dispatcher must be generated.
   - Cost: it fits inside the roadmap plan (slices 0 to 6, detailed in design document section 11).
2. **Embedded subprocesses inside one `payment-order` definition.**
   - Pros: one instance, no job hop per stage, and BPMN errors propagate natively inside one instance.
   - Cons: a stage cannot be reused by `payment-inbound-credit` or by a later batch family without copying it, and a bank cannot replace one stage without replacing the whole definition.
   - It fails the product owner's direction on reuse.
3. **One definition per payment type** (ADR-0003 option 3).
   - Pros: easy to read.
   - Cons: controls are copied into every definition and drift, and every new type means new BPMN.
4. **Business errors thrown as BPMN errors from children.**
   - The standard BPMN style, but in engine 1.0.0 an uncaught child error opens an incident in the child and leaves the parent waiting (EG-1). It would turn every limit refusal into an operator incident.
5. **Rail plug-ins as modules of one `rail-adapter` service.**
   - Pros: one deployable and one image.
   - Cons:
     - Each scheme certifies and releases on its own calendar.
     - Each needs its own egress zone, mTLS identity and scheme credentials.
     - A NAPAS defect would take FAST down with it.
     - A bank that buys only FAST would still run NAPAS code.
   - Rejected in favour of one adapter service per rail family.
6. **A runtime `bank-config` service holding the profile.**
   - Pros: one place to read configuration.
   - Cons: a new service on every payment's path; it duplicates data that `payments`, `ledger` and the Rule Engine already own; it breaks the "one owner per fact" rule.
   - Rejected. The profile is a bundle applied to the owners.
7. **Dynamic `calledElement` from a variable for the rail.**
   - The cleanest dispatcher, but engine 1.0.0 accepts only a static key (EG-6). It is adopted when the engine supports an allow-listed expression, and the dispatcher then stops being generated.

## Consequences
- **Easier**
  - Onboarding a second bank means a new profile folder and `tools/apply-profile.sh bank-b`. The parent definitions, the BFFs and service code stay the same (design document section 7).
  - Adding a rail or method is a change contained to its adapter (design document section 8, VietQR worked file by file).
  - Each check is tested once with the subprocess contract kit.
  - An auditor sees every decision with its rule version and the profile version.
- **Harder**
  - **Volume.** About 13 engine instances and about 250 history rows per payment (design document section 9). Partitioning, archiving and a lower history level for straight-through children are needed before production (ADR-0003 already flags this).
  - **Latency.** Each call costs one job hop. `jobs.poll-interval` must be set to 50 ms in `payment-process`; the 1 s default would add up to 32 s to a payment.
  - **Cockpit.** Operators follow a payment across child instances by business key only, until the engine adds a parent-child link (EG-5).
  - **Rollout.** The dispatcher is generated per tenant and must be regenerated whenever a rail is switched on.
- **Engine gaps** (to raise as issues on the engine project; none blocks the MVP because each has a workaround above)
  - **EG-1.** An uncaught BPMN error in a called child does not propagate to the call activity (a BPMN 2.0 deviation). The child's error code is lost, and the parent sees only `CHILD_FAILED`. *Workaround:* outcomes as data.
  - **EG-2.** Escalation does not cross the call boundary. *Workaround:* SLA escalation stays inside the child (repair).
  - **EG-3.** Version binding is either "latest" or a literal pin, and a pin breaks once a newer version is approved. There is no binding by version tag or by deployment. *Workaround:* the major version goes in the key.
  - **EG-4.** No compensation walks into a called child, and a call activity cannot be a compensation activity. *Workaround:* the explicit `pay-compensation-v1` with a `reservations` record.
  - **EG-5.** The cockpit has no parent-child navigation, the child-call history entries show as "other", and `InstanceSummary` has no parent id.
  - **EG-6.** No dynamic `calledElement`. *Workaround:* a generated dispatcher.
  - **EG-7.** The call result is always delivered by a polled job, so latency equals the poll interval when idle. *Request:* resume the parent in the same transaction when the child ends there, or wake the poller on commit.
- **Obligations if accepted**
  - Architecture keeps the contract table, the profile schema and the rail adapter API current.
  - The backend engineer builds the work breakdown in design document section 11, slice by slice.
  - QA builds the subprocess contract kit and the "second bank, zero parent change" test.
  - The delivery lead creates the issues from section 11.
  - The engine gaps EG-1 to EG-7 are raised on the engine project.
  - Overview section 3.3 and ADR-0003 carry a pointer to this ADR.
