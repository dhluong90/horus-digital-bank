# iam

Identity facts and customer step-up for HORUS Digital Bank. Port 8087. Database schema `iam` (Flyway). Keycloak (realm `horus-bank`) stays the identity provider. iam trusts only service tokens from the clients in `OIDC_ALLOWED_CLIENTS`; the tenant and the customer come from the token, or from `X-Tenant-Id` and `X-Customer-Id` when the token holds `svc:on-behalf`.

## What it does

- `GET /api/v1/parties/{partyId}/devices/{deviceId}/facts` (`svc:iam.read`): device binding facts for the cooling-off rules.
- Customer step-up (#372, ADR-0010), all with `Idempotency-Key`:
  - `POST /api/v1/step-ups` (`svc:iam.write`, channel BFFs): start a challenge bound to an action (`PAYMENT_ORDER_SIGN`, `PAYEE_ADD`, `PAYEE_RENAME`, `PAYEE_DELETE`, `PROXY_REGISTER`, `MONEY_LOCK_UNLOCK`, `CUSTOMER_LIMIT_RAISE`, `RECALL_REQUEST`, `STANDING_INSTRUCTION_AMOUNT_RAISE`, `MANDATE_APPROVE`, `MANDATE_LIMIT_RAISE`, `MANDATE_CANCEL` (GIRO direct debits, #313, #314); `PROXY_REMOVE` is accepted but unused, because removing a PayNow proxy needs no step-up in this version, see follow-up #422) and the facts the customer approves. Only a keyed HMAC of the facts, salted with the challenge id, is kept. An optional `display` (amount, masked payee) goes to the method for dynamic linking and is not stored. Starts per customer are serialised with a PostgreSQL advisory lock, so the rate limit (`429`) holds under parallel calls; after too many locked challenges in the lockout window the customer may start none (`423 STEP_UP_CUSTOMER_LOCKED`).
  - `POST /api/v1/step-ups/{challengeId}/verify` (`svc:iam.write`): check the proof. The method's check runs before the row lock; the locked step re-checks the state. A wrong proof uses an attempt; the last one locks the challenge. Success answers a one-time `stepUpToken`, minted once; any later verify answers `409 STEP_UP_ALREADY_VERIFIED` without a token. Only the token's hash is kept.
  - `POST /api/v1/step-ups/consume` (`svc:iam.step-up.consume`, acting services only, never a BFF): the acting service uses the token once, with the facts rebuilt from its own data. Another customer, another action, other facts, an expired token or a second use answer `422 STEP_UP_INVALID` and burn the token. `authorisationRef` is single-use.
- When step-up is needed is decided by the acting service's rule sets, not by iam.
- Every challenge, result and use writes a row to the append-only `iam_step_up_audit` and an `iam.step-up.*.v1` event to `iam.events.v1` through the outbox. Neither holds a proof, a token or a fact value.

```mermaid
sequenceDiagram
  autonumber
  participant App
  participant BFF as payments-bff
  participant IAM as iam
  participant Svc as acting service
  App->>BFF: POST /v1/payments/step-ups (action, paymentId or binding)
  BFF->>BFF: derive the order binding and display from the stored order
  BFF->>IAM: POST /api/v1/step-ups (svc:iam.write, on behalf of the customer)
  IAM-->>App: challengeId, method, expiresAt
  App->>BFF: POST .../{challengeId}/verify (proof)
  BFF->>IAM: verify
  IAM-->>App: stepUpToken (one-time, short-lived)
  App->>Svc: guarded request with stepUpToken
  Svc->>IAM: POST /api/v1/step-ups/consume (svc:iam.step-up.consume, token, binding from its own data)
  alt same customer, action and facts, first use, in time
    IAM-->>Svc: authorisationRef, authMethod
    Svc-->>App: done
  else anything else
    IAM-->>Svc: 422 STEP_UP_INVALID (token burned)
    Svc-->>App: start a new step-up
  end
```

## Payments operations roles (D-124, D-128)

The contract (`info.x-horus-operator-roles`, 0.7.0) catalogues the three back-office roles and their scopes: maker `payments-ops-maker` (`svc:payments.ops.read`, `svc:payments.ops.make`), checker `payments-ops-checker` (`read`, `svc:payments.ops.check`) and viewer `payments-ops-viewer` (`read`). Maker and checker also hold `payments:operator`, `svc:payments.callback-ops`, `svc:payments.recall-approve` (#665) and `svc:payments.held-decisions` (#676). The demo realm defines them as realm roles and maps each scope to exactly those roles; `OperatorRolesRealmTest` fails if the realm and the contract disagree, and `OperatorTokenTest` signs each demo operator in at a real Keycloak and compares the roles and scopes of the token. Every operator also holds the realm role `payments-operator`; it is mapped on the client `payments-operator` itself, because the client does not allow full scope and the API refuses a token without the role. `payments` enforces them (scope and role).

## Step-up methods

The method sits behind the `StepUpProofVerifier` port (ADR-0010): `prepare` inside the transaction (no network I/O), `deliver` after the commit (send the SMS with the amount and payee), `verify` with no lock held. A bank declares its own bean, for example an SMS gateway or a Keycloak passkey (WebAuthn) adapter; a passkey nonce goes back to the app in `methodData`. Without such a bean iam refuses to start.

The simulated verifier for demos exists only with `SPRING_PROFILES_ACTIVE=simulator`: every offered method passes with the one code in `IAM_STEP_UP_SIMULATED_CODE`, and a blank code refuses every proof. `SimulatorGuard` refuses to start when that code is set without the simulator profile.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8087 | HTTP port |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local PostgreSQL `iam` | database; set the password from the environment |
| `KAFKA_BOOTSTRAP` | localhost:9092 | outbox relay |
| `OIDC_ISSUER`, `OIDC_JWKS_URI`, `OIDC_AUDIENCE` | empty, empty, `iam` | token validation |
| `OIDC_ALLOWED_CLIENTS` | `payments-bff-svc,payment-process-svc,payments-svc` | service clients allowed to call |
| `SPRING_PROFILES_ACTIVE` | empty | `simulator` registers the demo verifier; compose sets it |
| `IAM_STEP_UP_BINDING_KEY` | none, required | HMAC key for the binding facts, at least 32 characters; from a vault in a bank, a laptop default in compose |
| `IAM_STEP_UP_SIMULATED_CODE` | empty (refuse all) | demo code, only with the `simulator` profile; compose sets `246810` |
| `IAM_STEP_UP_CHALLENGE_TTL` | 3m | time to pass a challenge |
| `IAM_STEP_UP_TOKEN_TTL` | 2m | time to use a passed step-up |
| `IAM_STEP_UP_MAX_ATTEMPTS` | 5 | wrong proofs before the lock |
| `IAM_STEP_UP_MAX_LOCKED_CHALLENGES` | 3 | locked challenges in the lockout window before the customer may start none |

Lockout and display (#398, #399): when a challenge locks and the lockout threshold is met, the customer's other pending challenges expire in the same transaction. For the actions in `amount-bound-actions` (default `PAYMENT_ORDER_SIGN`, `RECALL_REQUEST`, `STANDING_INSTRUCTION_AMOUNT_RAISE`, `MANDATE_APPROVE`, `MANDATE_LIMIT_RAISE`) the amount and currency shown come from the binding facts (`currency-fact`, `amount-fact`; defaults `currency`, `amountMinor`); a different shown amount is `422 STEP_UP_DISPLAY_MISMATCH`. While a customer is locked out the first refused start per `rate-window` is audited and published; the rest only increment the counter `iam.step-up.refused-starts.not-audited`. A start with no body is `400 MALFORMED_REQUEST`.

Other settings under `horus.iam.step-up` (`rate-window`, `max-challenges-per-window`, `lockout-window`, `actions`, `methods`) default to 15 minutes, 10, 24 hours, the four actions above and `PASSKEY,SMS_OTP`.

## Run locally

```bash
mvn -B -ntp -pl services/iam -am verify      # unit, API, concurrency and contract tests (Testcontainers PostgreSQL)
docker compose -f deploy/compose.yml up iam  # with Keycloak, PostgreSQL and Kafka
```

Sample step-up as payments-bff, for Satish (`C-1001`, tenant `bank-a`), with `$SVC` a `payments-bff-svc` token:

```bash
curl -s -X POST localhost:8087/api/v1/step-ups -H "Authorization: Bearer $SVC" \
  -H 'X-Tenant-Id: bank-a' -H 'X-Customer-Id: C-1001' -H 'Idempotency-Key: su-1' -H 'Content-Type: application/json' \
  -d '{"action":"PAYEE_ADD","method":"PASSKEY","binding":{"payeeType":"ACCOUNT","payeeRef":"DBSSSGSG:0123456789"}}'
curl -s -X POST localhost:8087/api/v1/step-ups/<challengeId>/verify -H "Authorization: Bearer $SVC" \
  -H 'X-Tenant-Id: bank-a' -H 'X-Customer-Id: C-1001' -H 'Idempotency-Key: su-2' -H 'Content-Type: application/json' \
  -d '{"proof":"246810"}'
```
