# Payments M1 to M7: remaining-work board

_Written 16 Dec 2026 by Tiến (delivery lead) from `main` at `af4381a`. Sources: `docs/roadmap-payments.md`, every open issue in GitHub milestones 7 to 13, its comments and its linked pull requests. Milestone 7 is Payments M1, milestone 8 is M2, and so on up to milestone 13 for M7. Sizes are AI-team days, my split of the milestone totals in the roadmap; they are estimates, not measurements._

## 1. Summary

71 issues are open across the seven milestones. Nothing is superseded (class D is empty).

| Class | Meaning | M1 | M2 | M3 | M4 | M5 | M6 | M7 | Total |
|---|---|---|---|---|---|---|---|---|---|
| A | Code merged, waits only on Luong's acceptance; stays open | 3 | 11 | 0 | 0 | 0 | 0 | 0 | 14 |
| B | Partly done | 2 | 1 | 0 | 0 | 0 | 0 | 0 | 3 |
| C | Not started | 13 | 0 | 9 | 10 | 8 | 9 | 5 | 54 |
| D | Superseded or obsolete | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |
| **Open** | | **18** | **12** | **9** | **10** | **8** | **9** | **5** | **71** |

Remaining build work is about **13.9 AI days**, about 7 working days elapsed at three parallel streams. Of that, 2.0 days is the simulator lane (#349 to #353 and #275), 2.1 days is M1 hardening, and 9.75 days is M3 to M7 as in the roadmap.

Not counted: **ADR-0012, ongoing customer re-screening** (merged as Proposed, not built, about 7 AI days for its M2 slice). No issue for it sits in milestones 7 to 13 (#496, its design issue, is closed). See section 5.

## 2. Board by milestone

### M1 Transfers: Pay Anyone in Singapore (milestone 7): 3 A, 2 B, 13 C

| Issue | Class | Evidence and what is left |
|---|---|---|
| #297 Customer App: Pay Anyone, Payees and PayNow ID | A | PRs #360, #429, #436, #438, #440, #443, #448 merged. Left-over polish is in the body of #448. |
| #381 Enforce Step-Up When Signing an Order | A | Delivered by #410 (merged 11 Dec), #409 (closed) and #473. Nothing left in the issue. |
| #402 Decision: Token Exchange at the Payments BFF | A | Decided by the product owner on 12 Dec (option C). ADR in #457, build in #468 (merged). Follow-up for reads has no issue yet (section 5). |
| #298 M1 Demo: Acceptance Run and Guide | B | Second run on a rebuilt stack: 22 of 22 checks pass. The acceptance record is PR #454, still open. Left: merge #454, then Luong accepts. |
| #385 Fix Flaky Outbox Order in OrderV2ApiTest | B | Test fixed in #383 (`pay_outbox.seq`). Left: `OutboxRelay` in `libs/horus-commons` still orders by `created_at, id`. |
| #411 Remove the Sign Contract Exception | C | Unblocked: #410 is on main and the payments contract is past 0.6.0. Three `oasdiff-err-ignore.txt` files carry "delete with #411". |
| #384 Re-Check Payee Name at Proxy Submit | C | Error code exists in the contract; no submit-time re-lookup in `services/payments`. |
| #388 Harden Pay Order Lookup Errors and Outbox | C | No PR. 422 mapping, concurrency test, `pay_outbox.seq` index. |
| #389 Safer Migrations Before First Deployment | C | No PR. `lock_timeout`, `CREATE INDEX CONCURRENTLY`. |
| #390 Tenant-Wide Cap on Proxy Lookups | C | No PR closes it. Also carries the balances-query fan-out limit from #405/#408. |
| #391 Tenant Guard Test Covers All Order Steps | C | No PR. |
| #387 CI: Widen Token Leak Grep and Self-Test | C | No PR. |
| #398 IAM: Harden Step-Up On-Behalf Scope and Lockout | C | No PR. Separate iam-only token for payments-svc (finding S1). |
| #399 IAM: Quieter Refused Starts and Empty-Body 400 | C | No PR. |
| #400 Payments BFF: Least Privilege and Input Limits | C | No PR. |
| #392 Security: Record ACL Trust in Customer Id in Threat Model | C | No PR. Residual risks from #404 await the product owner's written acceptance. |
| #191 Experience: Method list per tenant in payments-bff | C | `GET /v1/payments/methods` is absent; the BFF contract still has a TODO naming #191. Needed by #340. Rewrite the acceptance against the v2 contract first, as Mai asked. |
| #283 Decision: mandatory stages after #282 | C | Open decision. Stated assumption: stages stay as in profile `bank-a` v4. |

### M2 Controls: Limits and Scam Protection (milestone 8): 11 A, 1 B

| Issue | Class | Evidence and what is left |
|---|---|---|
| #299 Limits: Bank Caps per Payment Type, Four-Eyes | A | PR #481 merged. Follow-ups listed in its comments (AP-22 extensible enum) have no issue. |
| #301 Security: Step-Up and Transaction Signing | A | PR #473 merged. Per-profile threshold keys from Kiến's review are a recorded follow-up. |
| #302 Anti-Scam: Cooling-Off After a New Device | A | PR #483 merged. Follow-up: Keycloak `device_id` mapper and device ownership check in iam. |
| #304 Anti-Scam: Scam Scoring and Call-Back Hold | A | PRs #486, #471 merged. |
| #305 Controls: Kill Switch, Operator Block, Screening | A | PR #487 merged. |
| #306 Money Lock: Lock Funds as a Core Lien | A | PRs #470, #479, #480 merged. The "some money is locked" process step is a recorded follow-up. |
| #307 Design: Limits, Step-Up and Money Lock Screens | A | PRs #464, #465 merged. |
| #308 Customer App: Limits, Step-Up and Money Lock | A | PRs #477, #478, #485, #488, #489, #491, #493 merged; D-109 recorded. |
| #347 Core Contract: Place, Release and List Liens | A | PR #467 merged. |
| #203 Adapter SDK: Fraud and mule-list adapter | A | PR #471 merged. |
| #160 Counter reservation expiry sweep | A | PR #474 merged. |
| #309 M2 Demo: Acceptance Run and Guide | B | PRs #490, #494, #495 merged. PR #497 (own-account screening exemption hardening) is open and waits on Luong. Left: merge #497, then Luong accepts. |

### M3 Bills and Pay Later (milestone 9): 9 C

#350 (contract), #310, #311, #312, #313, #314, #315 (design), #316 (app), #317 (demo). No PRs. #313, #314 are blocked by #350.

### M4 Customers Know Where Money Is (milestone 10): 10 C

#349 (contract), #275 (simulated inbound credit), #318, #319, #320, #321, #322, #323 (design), #324 (app), #325 (demo). No PRs. #322 needs #349; #321 needs #275. The #348 shared balance they also need is merged (#366). #318 also takes the refusal wording request from the #190 triage.

### M5 Repair, Trace and Match (milestone 11): 8 C

#351 (contract), #326 (design), #327 (shell), #328, #329, #330, #331 (screens), #332 (demo). No PRs. #330 needs #351.

### M6 Overseas with FX (milestone 12): 9 C

#352, #353 (contracts), #333, #334, #335, #336, #337 (design), #338 (app), #339 (demo). No PRs. #333 to #335 need #352; #336 needs #353.

### M7 Acceptance (milestone 13): 5 C

#340 (new payment type by configuration), #341 (full demo stack and fault scenes), #342 (script and video), #343 (guide and release notes), #344 (acceptance with Luong). #341 needs #275, #350 and #352.

## 3. Dispatch plan

Rules applied: at most 3 heavy builds at once; one agent on the docker compose stack at a time (named in each wave); contracts and design before build; lane first; API before UI; M3 and M4 after M1, M5 after M4 (and M2), M6 after M2. Fix rounds go to a fresh agent past about 150k tokens.

```mermaid
flowchart LR
  W1["Wave 1: lane contracts, M1 closure, hardening, M3/M4 design"]:::lane --> W2["Wave 2: M3 and M4 backend, M5 and M6 design"]:::client
  W2 --> W3["Wave 3: M3/M4 app, M5 and M6 backend"]:::client
  W3 --> W4["Wave 4: M5/M6 app, #340, M3/M4 demos"]:::obs
  W4 --> W5["Wave 5: M5/M6 demos, guide"]:::obs
  W5 --> W6["Wave 6: full stack, script, acceptance"]:::external
  L["Luong: accept M1 and M2 from #454, #497"]:::external -.-> W1
  classDef lane fill:#E8F5E9,stroke:#2E7D32,color:#16231F
  classDef client fill:#E3F2FD,stroke:#1565C0,color:#16231F
  classDef obs fill:#ECEFF1,stroke:#546E7A,color:#16231F
  classDef external fill:#F3E5F5,stroke:#6A1B9A,color:#16231F
```

### Wave 1 (about 1.5 days, 4.45 AI days). Heavy builds: 3. Stack holder: Kiến.

| Stream | Issues | Owner | Branch | Depends on | Size |
|---|---|---|---|---|---|
| Lane contracts A | #349, #350, #351 | Kiến | `feat/hub-contract/349-351-lane` | none | 0.75 |
| Lane contracts B | #352, #353 | Kiến | `feat/hub-contract/352-353-lane` | none (second, after A) | 1.0 |
| Payments clean-up | #275 inbound credit simulator, #411, #384, #388, #385, #191 (BFF route) | Hải | `feat/payments/m1-closure-and-275` | #348 merged; #191 acceptance rewritten first | 1.1 |
| Security hardening | #398, #399, #400, #390, #391 | Hải (second agent) | `fix/iam-bff/m1-hardening` | none | 0.85 |
| CI and migrations | #387, #389 | Phát | `chore/ci/387-389-hardening` | none (light) | 0.2 |
| Design | #315, #323 | Mỹ | `feat/design/315-323-m3-m4-screens` | none (flows only; GIRO detail after #350) | 0.35 |
| Threat model | #392 | Kiến, An reviews | `docs/security/392-acl-trust` | none | 0.1 |
| M1 record | #298: merge #454 | Tín | PR #454 as is | none | 0.1 |

Heavy builds are Kiến's simulator work, Hải's payments clean-up and Hải's hardening. The stack is used only by Kiến's lane smoke runs; the other streams use unit and Testcontainers tests.

### Wave 2 (about 1.5 days, 2.9 AI days). Heavy builds: 3. Stack holder: the M4 Hải agent.

| Stream | Issues | Owner | Branch | Depends on | Size |
|---|---|---|---|---|---|
| M3 core | #310, #311, #312 | Hải | `feat/payments/310-312-bills-scheduled` | M1; #350 not needed | 0.9 |
| M3 GIRO | #313, #314 | Hải (second agent) | `feat/payments/313-314-giro` | #350 merged | 0.4 |
| M4 status | #318, #319, #320, #321, #322 | Hải (third agent) | `feat/payments/318-322-status-history` | #349, #275, #348 merged | 0.95 |
| Design | #326, #337 | Mỹ | `feat/design/326-337-backoffice-overseas` | none | 0.65 |

### Waves 3 to 6 (summary)

| Wave | Issues | Owner | Branch | Depends on | Size |
|---|---|---|---|---|---|
| 3 (1.4 d) | #316, #324 | Vy | `feat/customer-web/316-324-bills-status` | #310 to #314, #318 to #322, #315, #323 | 0.75 |
| 3 | #328, #329, #330 | Hải | `feat/payments/328-330-repair-trace-match` | M2 (#299 to #306), #351, M4 | 0.9 |
| 3 | #329 producer (rule decisions to the trace endpoint) | Hải | `feat/payment-process/329-rule-decision-producer` | #522 merged; cut from `main` after it | 0.4 |
| 3 | #333 to #336 | Hải (second agent) | `feat/payments/333-336-overseas` | #352, #353, M2 | 1.35 |
| 4 (1.0 d) | #327, #331 | Vy | `feat/back-office/327-331-shell-screens` | #326, #328 to #330 | 0.9 |
| 4 | #338 | Vy (second agent) | `feat/customer-web/338-overseas` | #337, #333 to #336 | 0.5 |
| 4 | #340 | Hải | `feat/payments/340-config-new-type` | #191, M3 types | 0.3 |
| 4 | #317, #325 (stack holder) | Tín | `test/payments/317-325-demos` | wave 3 app | 0.4 |
| 5 (1.0 d) | #332, #339 (stack holder) | Tín | `test/payments/332-339-demos` | wave 4 | 0.7 |
| 5 | #343 | Văn | `docs/payments/343-guide` | wave 4 | 0.1 |
| 6 (1.0 d) | #341 (stack holder first) | Phát | `chore/deploy/341-full-stack-faults` | #275, #350, #352 | 0.3 |
| 6 | #342, #344 (stack after Phát) | Văn, Tín, then Luong | `test/payments/342-344-acceptance` | #341, all demos | 0.3 |

Estimated finish: about 7 working days from the start of wave 1, with the roadmap's 21-day total unchanged in scope; the remaining days drop because M0 to M2 are done.

**#329 producer scope.** payment-process posts each rule decision to the trace endpoint after commit, with retry and dead-letter, a deterministic `decisionKey`, an `Idempotency-Key`, the `svc:payments.write` token, and the rule set, version and `publishedAt`. It ships with a contract test and an end-to-end trace check. M5 acceptance (#332) depends on it.

**Merge order for the back-office work:** #522 first, then #523 with a re-bump. The #329 producer is cut from `main` after #522 merges. The back office calls `payments` directly until `backoffice-bff` is built (D-141).

## 4. Risks to the plan

- Wave 1 has two Hải agents plus Kiến's simulator work. If three heavy builds exhaust the machine, move #390 and #391 to wave 2.
- #191 is on the path of #340 and needs its acceptance rewritten first; if Mai does not rewrite it, Hải does it in the plan comment.
- Kill criterion 3 (screen-heavy work is slower than the 43-test day) is not yet measured on M2's screens: M2 took longer than its 2.5 days. If M3 to M6 screens run over by more than 20 percent, bring the re-plan back to Luong.

## 5. Decisions needed

For Luong:
1. **Accept or reject M1 and M2.** M1: #297, #381, #402, and #298 after #454 merges. M2: #299 to #308, #347, #203, #160, and #309 after #497 merges. Record each verdict in the issue; issues stay open until then.
2. **PR #497** (own-account screening exemption) is waiting on him.
3. **ADR-0012, ongoing customer re-screening** (Proposed). He accepts its three open items. He also decides whether its M2 slice (about 7 AI days) is built before M7 or after. My recommendation is after M7: it adds a service outside the approved payments scope and would push the finish by about 3 elapsed days. No issues exist for it; issue creation is denied to me, so Un creates them.
4. **Residual risks of #404** (one owner per account and others), for his written acceptance in #392.

For Mai as product owner for use cases:
5. **#283** mandatory stages. The assumption (only reservation and hub submit are mandatory) stands unless she decides otherwise.
6. **#191** acceptance rewritten against the v2 contract.
7. **Backlog pull-in:** 24x7 scam report and case queue (#208, #209) stay out unless she and Luong want about 1 day added.

For Un (issue creation is denied to me): create issues for the follow-ups recorded only in comments: #402 (reads keep headers until before a bank pilot), #299 (AP-22 extensible enum), #301 (threshold keys per profile), #302 (`device_id` mapper and ownership check), #306 (money-locked process step).
