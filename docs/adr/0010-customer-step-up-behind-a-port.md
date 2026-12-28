# ADR-0010: Customer step-up in iam, with the method behind a port

- Status: Proposed (architecture review of #382; the product owner accepts the slice)
- Date: 2026-12-11
- Deciders: architecture (proposes), security review, product owner (accepts)
- Scope: `services/iam` (step-up API, schema `iam_step_up_*`, AsyncAPI `iam.step-up.*.v1`), `experience/payments-bff` (the "Confirm it's you" routes), `deploy/keycloak` (scope `svc:iam.step-up.consume`)
- Contract: [`services/iam/api/openapi.yaml`](../../services/iam/api/openapi.yaml) (`/api/v1/step-ups`), [`services/iam/api/asyncapi.yaml`](../../services/iam/api/asyncapi.yaml), [`experience/payments-bff/api/openapi.yaml`](../../experience/payments-bff/api/openapi.yaml) (`/v1/payments/step-ups`)

## Context

Gap G5: a payment order, a new payee or a PayNow link must be approved with a customer step-up that is one-time, short-lived, tied to the customer and the exact facts approved, and not replayable (#372). Keycloak is the identity provider (CLAUDE.md non-negotiable 5), but it has no notion of "this proof approves SGD 100 to DBS ****6789, once". The security review of the first version (#382) found that the demo verifier was the default bean, the guess budget could be raced, the binding came from the app, and the BFF could burn the token it relays. The architecture review asked for no network I/O under a database lock and a field for a passkey nonce.

## Decision

1. **Keycloak stays the identity; iam owns the step-up record.** iam issues a challenge, checks the proof through a port and hands out a one-time token. Who the customer is comes only from the token (or the on-behalf headers of a trusted service token). When step-up is needed is decided by the acting service's rule sets, not by iam.
2. **The method sits behind `StepUpProofVerifier`.** `prepare` runs inside the challenge transaction and does no I/O; `deliver` runs after the commit (send the SMS with the amount and payee); `verify` runs with no lock held, and a locked step then re-checks the state and applies the result. A passkey nonce goes back to the app in the additive `methodData`. A bank declares its own bean (SMS gateway, Keycloak WebAuthn adapter). The simulated verifier exists only under the `simulator` profile, `SimulatorGuard` refuses the demo code anywhere else, and iam refuses to start with no verifier.
3. **No network I/O under a database lock.** Starts per customer are serialised with a transaction-scoped advisory lock; verify and consume lock the challenge row with `FOR UPDATE`. Nothing inside those transactions calls out.
4. **Bound guess budget.** Rate limit per customer and window (`429`), a fixed attempt budget per challenge (the last wrong proof locks it), and a customer lockout after a configured number of locked challenges in the lockout window (`423 STEP_UP_CUSTOMER_LOCKED`, audited and published as `iam.step-up.refused.v1` with outcome `CUSTOMER_LOCKED`). All thresholds are configuration.
5. **Binding is derived by the server and kept as a keyed hash.** The BFF derives the `PAYMENT_ORDER_SIGN` facts (accounts, currency, amount) from the stored order and passes the amount and masked payee as `display` for dynamic linking. iam stores only HMAC-SHA256 (key from `IAM_STEP_UP_BINDING_KEY`) of the challenge id and the canonical facts, compares in constant time, and keeps only a keyed fingerprint in the idempotency table.
6. **One-time token, one-time use.** The token is minted once; any later verify answers `409` without a token. The acting service consumes it with the binding rebuilt from its own data; any mismatch answers one generic `422 STEP_UP_INVALID`, burns the token and writes the precise reason to the append-only audit only. `authorisationRef` is single-use.
7. **Dedicated consume scope.** `svc:iam.step-up.consume` is granted to acting services (payments-svc for orders, customer-svc for payees), never to a channel BFF. The BFF holds `svc:iam.write` (start and verify).

```mermaid
stateDiagram-v2
  [*] --> PENDING: challenge (prepare in tx, deliver after commit)
  PENDING --> PENDING: wrong proof, attempts left
  PENDING --> LOCKED: last wrong proof
  PENDING --> EXPIRED: verify after expiresAt
  PENDING --> VERIFIED: right proof (token minted once)
  VERIFIED --> CONSUMED: consume, same customer, action and facts, in time
  VERIFIED --> REVOKED: consume refused (token burned)
  LOCKED --> [*]
  EXPIRED --> [*]
  CONSUMED --> [*]
  REVOKED --> [*]
```

```mermaid
sequenceDiagram
  autonumber
  participant BFF as payments-bff
  participant IAM as iam
  participant DB as PostgreSQL
  participant M as step-up method
  BFF->>IAM: start (svc:iam.write)
  IAM->>DB: advisory lock per customer, lockout and rate checks, insert, audit, outbox
  IAM->>M: deliver after commit (amount, masked payee)
  BFF->>IAM: verify (proof)
  IAM->>M: verify, no lock held
  IAM->>DB: SELECT FOR UPDATE, re-check state, apply, audit
  Note over IAM,DB: consume (svc:iam.step-up.consume) locks by token hash and compares the HMAC in constant time
```

## Specification

| Id | Statement | Test |
|---|---|---|
| SU-01 | A verified step-up works once; a same-key replay answers the first result; another use is refused and audited | `StepUpApiTest.satishAddsAPayeeWithOneVerifiedStepUpThatWorksOnce` |
| SU-02 | A changed amount or action is refused and burns the token | `StepUpApiTest.aStepUpForSgd100CannotSignSgd1000AndIsBurnedAfterTheTry` |
| SU-03 | Another customer can neither verify nor use it | `StepUpApiTest.anotherCustomerCanNeitherVerifyNorUseIt` |
| SU-04 | The last allowed wrong proof locks the challenge | `StepUpApiTest.theThirdWrongProofLocksTheChallenge` |
| SU-05 | An expired challenge or token is refused | `StepUpApiTest.anExpiredChallengeOrTokenIsRefused` |
| SU-06 | A verify replay mints no token without a proof | `StepUpApiTest.aVerifyReplayMintsNoTokenWithoutAProof` |
| SU-07 | The channel BFF token cannot consume | `StepUpApiTest.theChannelBffTokenCannotConsume` |
| SU-08 | The rate limit holds under parallel starts | `StepUpApiTest.twentyParallelStartsGiveExactlyTheFourAllowed` |
| SU-09 | Parallel wrong proofs never exceed the attempt budget | `StepUpApiTest.parallelWrongProofsNeverExceedTheAttemptBudget` |
| SU-10 | Parallel right proofs mint one token; parallel uses consume it once | `StepUpApiTest.parallelRightProofsMintOneTokenAndParallelUsesConsumeItOnce` |
| SU-11 | A customer with too many locked challenges cannot start another until the window passes | `StepUpApiTest.aCustomerWithThreeLockedChallengesCannotStartAFourth` |
| SU-12 | The audit and events hold no secret; the audit is append-only | `StepUpApiTest.theAuditTrailHoldsNoSecretAndCannotBeChanged` |
| SU-13 | The demo verifier exists only under the simulator profile; iam refuses to start without a verifier | `SimulatorGuardTest` |
| SU-14 | The BFF binds the stored order, not what the app sent; an unknown order is 404 | `StepUpBffApiTest.signingAnOrderBindsTheStoredAmountAndPayeeNotWhatTheAppSent`, `signingAnUnknownOrderIs404AndIamIsNotCalled` |
| SU-15 | payments signs an order only after spending the step-up at iam with the binding of the stored order and the order's party; it records only what iam answers | `OrderV2SignApiTest.satishSignsSgd1000WithHisStepUpAndPaymentsRecordsWhatIamAnswered`, `theCallerCannotNameTheAuthorisationItself` |
| SU-16 | A token iam refuses (another amount, another order, expired) leaves the order in PENDING_AUTH | `OrderV2SignApiTest.aStepUpForAnotherAmountOrAnExpiredTokenIsRefusedAndTheOrderStaysPendingAuth`, `CustomerStepUpContractTest` |
| SU-17 | iam unreachable, slow, 5xx or refusing the service token: nothing is signed (fail closed) | `OrderV2SignApiTest.whenIamIsDownNothingIsSignedAndTheSameKeyWorksOnceIamIsBack`, `RestCustomerStepUpTest` |
| SU-18 | An `authorisationRef` signs one order once; a same-key replay answers the first result without a second consume | `OrderV2SignApiTest.oneAuthorisationReferenceSignsOneOrderOnly`, `aReplayWithTheSameKeyAnswersTheFirstResultAndDoesNotSpendAgain` |
| SU-19 | A payee is added, renamed or deleted only after iam accepts a one-time step-up for the facts customer rebuilt itself; nothing changes when it is missing, refused or iam is down | `PayeeManagementApiTest.satishAddsADbsAccountWithAStepUpBoundToTheAccountHeApproved`, `addingWithoutAStepUpTokenChangesNothing`, `aStepUpIamRefusesChangesNothingAndTheAnswerIsGeneric`, `whenIamIsDownNothingChangesAndTheSameKeyWorksOnceItIsBack` |
| SU-20 | Another customer's payee and an unknown id answer the same 404; a payee of another tenant is not found | `PayeeManagementApiTest.anotherCustomersPayeeAndAnUnknownIdAnswerTheSame404`, `aPayeeOfAnotherTenantIsNotFoundEvenForTheSamePartyId` |
| SU-21 | A payment to a payee that is not known (saved and already paid with a confirmation) needs step-up whatever the amount (D-165), keyed by the payee; a claimed payee id that is not the order's creditor does not help | `FirstPaymentToPayeeApiTest.theFirstPaymentToANewPayeeIsRefusedUntilSignedThenTheNextOneNeedsNoStepUp`, `anEstablishedPayeeIdClaimedForAnotherAccountIsStillAFirstPayment`; `OrderV2NewPayeeTest` |
| SU-22 | The BFF relays the token for one call and limits attempts per customer | `PayeeChangesApiTest.aCustomerWhoKeepsTryingTokensIsSlowedDown`, `satishAddsAnAccountAndTheTokenIsRelayedForThatOneCall` |
| SU-23 | `svc:on-behalf` and `svc:iam.step-up.consume` are for iam only: payments-svc asserts customers at iam alone; its token for core-acl and payment-hub-acl carries neither, and an ACL never calls `requireCustomer()` | `ServiceOnlyScopeTest.thePaymentsServiceDefaultTokenCarriesNoOnBehalfOrStepUpScope`, `ServiceTokenProviderTest`, `coreacl.ArchitectureTest.neverTrustsACustomerNamedByTheCaller`, `paymenthubacl.ArchitectureTest.neverTrustsACustomerNamedByTheCaller` |
| SU-24 | A customer locked out has no other open challenge: the pending ones expire in the same transaction | `StepUpApiTest.aLockoutExpiresTheCustomersOtherPendingChallenges` |
| SU-25 | For `PAYMENT_ORDER_SIGN` the amount and currency shown come from the signed facts; a different shown amount is `422 STEP_UP_DISPLAY_MISMATCH` | `StepUpApiTest.anOrderSignChallengeShowingAnotherAmountThanTheSignedFactsIsRefused` |
| SU-26 | A refused start while locked out writes one audit row and event per rate window; the rest only move a counter; an empty body is `400` | `StepUpApiTest.aLoopOfRefusedStartsWritesOneAuditRowPerWindowAndCountsTheRest`, `anEmptyOrNullBodyOnTheChallengeStartIsA400NotA500` |
| SU-27 | A step-up spent at iam whose order was not signed leaves a WARN log and an audit row (`step-up spent, order not signed`) | `OrderV2SignApiTest.oneAuthorisationReferenceSignsOneOrderOnly`, `aFailureAfterIamConsumedSignsNothingAndTheSameKeyRetrySignsOnce` |

**Scope of `svc:on-behalf`.** payments-svc asserts customers at iam only. The realm gives payments-svc `svc:on-behalf`, `svc:iam.step-up.consume` and the customer scopes as optional client scopes. payments asks for them on two separate tokens, one for iam (audience iam) and one for the customer service (audience customer), and the token it sends to core-acl and payment-hub-acl carries neither. A later ACL endpoint that called `requireCustomer()` would trust a header from a caller that is not meant to name a customer; `ArchitectureTest` in both ACLs forbids the call. The alternative, a per-audience on-behalf scope, is not taken: the audience of the token already keeps `svc:on-behalf` from being replayed to iam by another service.

What each token carries. Keycloak adds a client's default scopes to every client-credentials token; the `scope` parameter adds only optional scopes. The ACL token therefore holds the default scopes alone (the `core-acl` and `payment-hub-acl` read and write scopes) and carries neither `svc:on-behalf` nor `svc:iam.step-up.consume`. The iam token and the customer token carry those defaults as well, with the audiences of both ACLs, plus the optional scopes they asked for. The claim that matters holds: a compromised ACL cannot replay its token to iam or name a customer. The reverse is open: iam or the customer service could replay its token to an ACL. Impact is low because an ACL never calls `requireCustomer()`. Making the ACL scopes optional and asking for them in `aclTokenProvider` would close it; it is not done in M1.

**Open item before a second tenant.** Without `svc:on-behalf`, `Caller.from` honours `X-Tenant-Id` only when it equals the token's own `tenant_id`, so the ACL calls of payments-svc work for the one tenant fixed in the realm client and fail with `TENANT_FORBIDDEN` for any other. Before a second tenant, one of two things is needed: a tenant-only delegation scope (for example `svc:act-for-tenant`, checked against `allowed_tenants`, never able to name a customer, read separately from `svc:on-behalf` in `Caller`), or one `payments-svc` client per tenant. The scope is preferred; one client per tenant multiplies secrets. The choice is recorded here when made, with a two-tenant test through both ACL stubs.

## Consequences

- A bank plugs in its SMS gateway or Keycloak passkey without changing iam or the contract; the demo runs with `SPRING_PROFILES_ACTIVE=simulator`.
- `iam.step-up.refused.v1` outcome values are additive; consumers treat an unknown value as a refusal.
- payments calls consume inside `signPaymentOrderV2`, outside any transaction, and fails closed when iam is unreachable; the single use of `authorisationRef` is recorded in `pay_step_up_use` in the signing transaction (#381).
- Rotating `IAM_STEP_UP_BINDING_KEY` invalidates open challenges only (minutes); no stored data needs migration.
