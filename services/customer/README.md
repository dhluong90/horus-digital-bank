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
