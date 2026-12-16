# customer

System service: parties, account relationships, payees and alerts. Port 8086, schema `customer`.

## Payees (#294)

The customer service owns the saved payees. A customer changes them only with a one-time step-up that this service spends at iam (ADR-0010), outside any database transaction, with the facts rebuilt here from the request and the stored payee.

| Call | Step-up action and facts | Notes |
|---|---|---|
| `POST /api/v1/parties/{partyId}/payees` | `PAYEE_ADD`: `payeeType` (`ACCOUNT` or `PROXY`), `payeeRef` (`bankCode:account` or `PROXYTYPE:value`) | same destination twice is `409 PAYEE_EXISTS` |
| `POST /api/v1/parties/{partyId}/payees/{payeeId}:rename` | `PAYEE_RENAME`: `payeeId`, `name` | |
| `DELETE /api/v1/parties/{partyId}/payees/{payeeId}` | `PAYEE_DELETE`: `payeeId` | saving it again makes a new payee |
| `POST /api/v1/parties/{partyId}/payees/{payeeId}/first-payment` | none (payments spent the step-up) | clears `newPayee`; first call wins |

- Needs `svc:customer.write` and `svc:on-behalf`; `partyId` must be the customer the calling service acts for (`403 CUSTOMER_MISMATCH` otherwise). Another customer's payee and an unknown id both answer `404 PAYEE_NOT_FOUND`.
- The step-up token goes in `X-Step-Up-Token` for that call only; it is never stored, logged, audited or put in an event. Missing: `422 STEP_UP_REQUIRED`. Not accepted by iam: one generic `422 STEP_UP_INVALID`. iam down or slow: `503 STEP_UP_UNAVAILABLE`, nothing changes.
- Every call needs an `Idempotency-Key`; a replay answers the first result (`Idempotency-Replayed: true`) and iam spends the token once.
- `POST .../payees/{payeeId}/first-payment` is called by `payments-svc` only and needs `svc:customer.payee.first-payment` (plus `svc:on-behalf`); the BFF holds `svc:customer.write` and gets 403 there.
- Every change writes an append-only `cus_payee_audit` row (who, what, which step-up reference and method; no token, no account number) and an outbox event `customer.payee.added.v1`, `.renamed.v1`, `.deleted.v1` keyed by the payee id.
- `newPayee` is true until the first payment to the payee was signed with step-up. It is keyed by the payee, not the account number.

## Ongoing re-screening, slice 1 (ADR-0012, #309)

The foundation is a self-contained module (`domain/screening`, `application/service/screening`, `adapter/out/persistence/screening`; tables `cus_party_hold`, `cus_screening_case`, `cus_control_change`, `cus_control_audit`) so it can move to a `compliance` service later. It has no HTTP route yet: the operator API and sign-in come with slice 3, the run, poll, sweep and screening endpoints with slice 2.

- **Hold ledger.** `cus_party.restricted` and `status` are a projection of the active holds, written only by the hold service under the party row lock. A LIFT releases the hold of its own case; the party stays restricted while another hold is active. Rows restricted or suspended before V8 keep a `LEGACY` hold.
- **Case.** One case per party, list entry and entry version while open. A later run only advances `last_seen_run_id` and the case `version`. A dismissed case reopens when the entry version changed or the class rose.
- **Interim hold.** A `TRUE_HIT` places an `INTERIM` hold by the system in the same transaction as the case. Only an approved proposal drops it.
- **Maker-checker.** Propose, approve and reject are bound to the case version and an immutable hash, run in one transaction that locks proposal, case, party in that order, refuse self-approval in the service, and need an `Idempotency-Key`.
- **Audit.** `cus_control_audit` is append-only: `UPDATE`, `DELETE` and `TRUNCATE` raise through triggers, and the table belongs to the no-login role `customer_audit_owner` (the service role holds `SELECT, INSERT` only; `customer_audit_reader` reads). V8 creates both roles; the migration user needs the right to create roles on the first run, or a DBA creates them and grants the migration user temporary membership of `customer_audit_owner`. The hash chain and export are a later slice.

| Variable | Default | Meaning |
|---|---|---|
| `CUSTOMER_RESCREEN_BANK_PROFILE` | `false` | true turns on the bank floors; startup fails on `SINGLE` roles mode, the interim hold off, or neither `RESTRICT` nor `SUSPEND` enabled |
| `CUSTOMER_RESCREEN_ROLES_MODE` | `SINGLE` | `SINGLE` (demo): maker and checker of `DISMISS` and `LIFT` hold `compliance-operator`; `SPLIT` (bank): analyst proposes, approver decides |
| `CUSTOMER_RESCREEN_ROLE_OPERATOR`, `_ROLE_ANALYST`, `_ROLE_APPROVER` | `compliance-operator`, `compliance-analyst`, `compliance-approver` | realm role names |
| `CUSTOMER_RESCREEN_ACTIONS` | `RESTRICT,SUSPEND` | which of the two a bank enables |
| `CUSTOMER_RESCREEN_INTERIM_HOLD`, `CUSTOMER_RESCREEN_INTERIM_MIN_CLASS` | `true`, `TRUE_HIT` | the interim hold and the weakest class that places it |

## Settings

| Variable | Default | Meaning |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local customer database | PostgreSQL |
| `IAM_URL` | http://localhost:8087 | where step-ups are spent |
| `SERVICE_TOKEN_URI` | empty | token endpoint of Keycloak |
| `CUSTOMER_SVC_CLIENT_ID`, `CUSTOMER_SVC_CLIENT_SECRET` | `customer-svc`, empty | this service's own client (scopes `svc:iam.step-up.consume`, `svc:on-behalf`); set the secret from the environment |
| `OIDC_ALLOWED_CLIENTS` | `customer-bff-svc,payment-process-svc,payments-bff-svc,payments-svc` | service clients that may call |
| `CUSTOMER_BANK_NAME`, `CUSTOMER_CONTACT_VISIBLE_PREFIX`, `CUSTOMER_CONTACT_VISIBLE_SUFFIX` | `Harbour Bank`, 3, 4 | `GET /api/v1/parties/{partyId}/contact` (#304): the bank's display name and how many leading characters and trailing digits of the mobile number stay visible (`+65 •••• 4567`). The full number is never returned; the caller must act for the party (`403 CUSTOMER_MISMATCH`), no number is `404 CONTACT_NOT_FOUND` |
| `CUSTOMER_PAYEES_MAX`, `CUSTOMER_PAYEE_NAME_MAX` | 50, 60 | payees per customer, longest name |

Run the tests: `mvn -pl services/customer verify` (needs Docker for Testcontainers).
