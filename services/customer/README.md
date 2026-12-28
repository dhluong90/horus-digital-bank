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
- `newPayee` is true until a payment to the payee that the customer confirmed with step-up was sent. It is keyed by the payee, not the account number. Paying the same account without its `payeeId` neither reads nor clears it.

## Ongoing re-screening, slice 1 (ADR-0012, #309)

The foundation is a self-contained module (`domain/screening`, `application/service/screening`, `adapter/out/persistence/screening`; tables `cus_party_hold`, `cus_screening_case`, `cus_control_change` in schema `customer`, and `cus_control_audit` in schema `customer_audit`). It has no HTTP route yet: the operator API and sign-in come with slice 3, the run, poll, sweep and screening endpoints with slice 2.

- **Hold ledger.** `cus_party.restricted` and `status` are derived by the database from the active holds: a trigger on `cus_party_hold` rewrites them, a trigger on `cus_party` refuses any write that disagrees (a new party cannot start restricted), and a deferred constraint trigger checks the equality again at commit. The seed inserts holds only. A LIFT releases the hold of its own case; the party stays restricted while another hold is active. Rows restricted or suspended before V8 keep a `LEGACY` hold, with an audit row each.
- **Foreign keys.** Holds, cases and proposals have composite foreign keys to `cus_party` (`ON DELETE RESTRICT`), and a proposal's party must be its case's party. Product decision: we keep the keys. If this module ever moves out of the customer service, they are replaced by an ACL check on the party (a call to the customer API), not dropped.
- **Case.** One case per party, list entry and entry version while open. A later run only advances `last_seen_run_id` and the case `version`. A dismissed case reopens when the entry version changed or the class rose.
- **Interim hold.** A `TRUE_HIT` places an `INTERIM` hold by the system in the same transaction as the case. Only an approved proposal drops it.
- **Maker-checker.** Propose, approve and reject are bound to the case version and a keyed seal (HMAC-SHA256 over tenant, party, maker, action, reason, case and version; key `CUSTOMER_RESCREEN_HASH_KEY`), run in one transaction that locks proposal, case, party in that order, refuse self-approval in the service, and need an `Idempotency-Key`. Holds and proposals are append-only for every role (no delete; only the release or the decision columns change), by trigger.
- **Audit.** Each row names the party, the case, the proposal seal, the maker's reason, the checker's reason and a correlation id (the idempotency key, or the run id). A refused self-approval, role failure or tampered proposal is audited in its own transaction before the refusal is returned.

### Database roles and the audit custody

Three roles, so the service cannot destroy or rewrite the audit. The roles are cluster-wide: every customer database in one PostgreSQL cluster shares `customer_audit_owner` and `customer_audit_reader`.

| Role | Used by | Holds |
|---|---|---|
| migrator (`customer` in compose) | Flyway at deploy time only; never put its credential in the running service | owns the database and schema `customer`; member of `customer_audit_owner` WITH INHERIT FALSE, SET TRUE |
| runtime (`customer_app`, `CUSTOMER_DB_RUNTIME_ROLE`) | the service (`DB_USER`) | DML on `customer`; `SELECT, INSERT` on the audit table; no DDL, no `CREATEROLE`, no role membership |
| `customer_audit_owner`, `customer_audit_reader` | nobody logs in | the owner owns schema `customer_audit` and the audit table (both triggers `ENABLE ALWAYS`); the reader selects |

A DBA creates the roles once (PostgreSQL 16 or later; V8 refuses with this text if a step is missing and never grants itself a role):

```sql
CREATE ROLE customer_audit_owner NOLOGIN;
CREATE ROLE customer_audit_reader NOLOGIN;
CREATE ROLE customer_app LOGIN PASSWORD '...';          -- runtime, no CREATEROLE
GRANT customer_audit_owner TO <migrator> WITH INHERIT FALSE, SET TRUE;
```

The compose stack does this in `deploy/compose/postgres-init.sh`. An existing `pgdata` volume does not re-run that script; run once, or `docker compose down -v` to start fresh:

```sh
docker compose exec postgres psql -U postgres -c "CREATE ROLE customer_audit_owner NOLOGIN; CREATE ROLE customer_audit_reader NOLOGIN; CREATE ROLE customer_app LOGIN PASSWORD 'horus-demo'; GRANT customer_audit_owner TO customer WITH INHERIT FALSE, SET TRUE;"
```

With `CUSTOMER_DB_RUNTIME_ROLE` empty (local runs and tests) one user is both migrator and runtime and V8 grants the audit `SELECT, INSERT` to it; do not run a bank that way. `AuditCustodyTest` proves the split as a non-superuser on PostgreSQL 17: the runtime role is refused `DROP`, `UPDATE`, `DELETE`, `TRUNCATE`, `GRANT customer_audit_owner`, `SET ROLE`, `DISABLE TRIGGER` and `session_replication_role`.

Reconciliation query for the runbook (must return no row):

```sql
SELECT p.tenant_id, p.party_id FROM cus_party p
WHERE (p.restricted, p.status) IS DISTINCT FROM (SELECT o_restricted, o_status FROM cus_party_expected(p.tenant_id, p.party_id, p.lifecycle_status));
```

| Variable | Default | Meaning |
|---|---|---|
| `CUSTOMER_RESCREEN_BANK_PROFILE` | `true` | the bank floors are on; startup fails on `SINGLE` roles mode, the interim hold off, or neither `RESTRICT` nor `SUSPEND` enabled. A demo sets `false` explicitly |
| `CUSTOMER_RESCREEN_HASH_KEY` | none, required | secret that seals proposals; from the secret store, never committed |
| `CUSTOMER_RESCREEN_ROLES_MODE` | `SPLIT` | `SPLIT` (bank): analyst proposes, approver decides `DISMISS` and `LIFT`; `SINGLE` (demo, needs bank-profile false): both hold `compliance-operator` |
| `CUSTOMER_RESCREEN_ROLE_OPERATOR`, `_ROLE_ANALYST`, `_ROLE_APPROVER` | `compliance-operator`, `compliance-analyst`, `compliance-approver` | realm role names |
| `CUSTOMER_RESCREEN_ACTIONS` | `RESTRICT,SUSPEND` | which of the two a bank enables |
| `CUSTOMER_RESCREEN_INTERIM_HOLD`, `CUSTOMER_RESCREEN_INTERIM_MIN_CLASS` | `true`, `TRUE_HIT` | the interim hold and the weakest class that places it |
| `CUSTOMER_DB_RUNTIME_ROLE`, `SPRING_FLYWAY_USER`, `SPRING_FLYWAY_PASSWORD` | empty | the runtime role V8 grants to; the migrator's credentials |

## Settings

| Variable | Default | Meaning |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local customer database | PostgreSQL |
| `IAM_URL` | http://localhost:8087 | where step-ups are spent |
| `HORUS_SERVICE_TOKEN_CONNECT_TIMEOUT`, `HORUS_SERVICE_TOKEN_READ_TIMEOUT` | PT1S, PT3S | how long to wait for the token endpoint. After a failure the service does not ask again for 2 seconds; a token that is still valid stays in use |
| `SERVICE_TOKEN_URI` | empty | token endpoint of Keycloak |
| `CUSTOMER_SVC_CLIENT_ID`, `CUSTOMER_SVC_CLIENT_SECRET` | `customer-svc`, empty | this service's own client (scopes `svc:iam.step-up.consume`, `svc:on-behalf`); set the secret from the environment |
| `OIDC_ALLOWED_CLIENTS` | `customer-bff-svc,payment-process-svc,payments-bff-svc,payments-svc` | service clients that may call |
| `CUSTOMER_BANK_NAME`, `CUSTOMER_CONTACT_VISIBLE_PREFIX`, `CUSTOMER_CONTACT_VISIBLE_SUFFIX` | `Harbour Bank`, 3, 4 | `GET /api/v1/parties/{partyId}/contact` (#304): the bank's display name and how many leading characters and trailing digits of the mobile number stay visible (`+65 •••• 4567`). The full number is never returned; the caller must act for the party (`403 CUSTOMER_MISMATCH`), no number is `404 CONTACT_NOT_FOUND` |
| `CUSTOMER_PAYEES_MAX`, `CUSTOMER_PAYEE_NAME_MAX` | 50, 60 | payees per customer, longest name |

Run the tests: `mvn -pl services/customer verify` (needs Docker for Testcontainers).
