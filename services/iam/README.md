# iam

Identity facts and customer step-up for HORUS Digital Bank. Port 8087. Database schema `iam` (Flyway). Keycloak (realm `horus-bank`) stays the identity provider. iam trusts only service tokens from the clients in `OIDC_ALLOWED_CLIENTS`; the tenant and the customer come from the token, or from `X-Tenant-Id` and `X-Customer-Id` when the token holds `svc:on-behalf`.

## What it does

- `GET /api/v1/parties/{partyId}/devices/{deviceId}/facts` (`svc:iam.read`): device binding facts for the cooling-off rules.
- Customer step-up (#372), all `svc:iam.write`, all with `Idempotency-Key`:
  - `POST /api/v1/step-ups`: start a challenge bound to an action (`PAYMENT_ORDER_SIGN`, `PAYEE_ADD`, `PROXY_REGISTER`, `PROXY_REMOVE`) and the facts the customer approves. Only a salted hash of the facts is kept.
  - `POST /api/v1/step-ups/{challengeId}/verify`: check the proof. A wrong proof uses an attempt; the last one locks the challenge. Success answers a one-time `stepUpToken`; only its hash is kept.
  - `POST /api/v1/step-ups/consume`: the acting service uses the token once, with the facts rebuilt from its own data. Another customer, another action, other facts, an expired token or a second use answer `422 STEP_UP_INVALID` and burn the token.
- When step-up is needed is decided by the acting service's rule sets, not by iam.
- Every challenge, result and use writes a row to the append-only `iam_step_up_audit` and an `iam.step-up.*.v1` event to `iam.events.v1` through the outbox. Neither holds a proof, a token or a fact value.

```mermaid
sequenceDiagram
  autonumber
  participant App
  participant BFF as payments-bff
  participant IAM as iam
  participant Svc as acting service
  App->>BFF: POST /v1/payments/step-ups (action, binding)
  BFF->>IAM: POST /api/v1/step-ups (service token, on behalf of the customer)
  IAM-->>App: challengeId, method, expiresAt
  App->>BFF: POST .../{challengeId}/verify (proof)
  BFF->>IAM: verify
  IAM-->>App: stepUpToken (one-time, short-lived)
  App->>Svc: guarded request with stepUpToken
  Svc->>IAM: POST /api/v1/step-ups/consume (token, action, binding from its own data)
  alt same customer, action and facts, first use, in time
    IAM-->>Svc: authorisationRef, authMethod
    Svc-->>App: done
  else anything else
    IAM-->>Svc: 422 STEP_UP_INVALID (token burned)
    Svc-->>App: start a new step-up
  end
```

## Step-up methods

The method sits behind the `StepUpProofVerifier` port. The default bean is a simulated verifier for demos: every offered method (`PASSKEY` for Face ID, `SMS_OTP`) passes with the one code in `IAM_STEP_UP_SIMULATED_CODE`, and a blank code refuses every proof. A bank replaces it by declaring its own `StepUpProofVerifier` bean, for example an SMS gateway or a Keycloak passkey (WebAuthn) adapter.

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8087 | HTTP port |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local PostgreSQL `iam` | database; set the password from the environment |
| `KAFKA_BOOTSTRAP` | localhost:9092 | outbox relay |
| `OIDC_ISSUER`, `OIDC_JWKS_URI`, `OIDC_AUDIENCE` | empty, empty, `iam` | token validation |
| `OIDC_ALLOWED_CLIENTS` | `payments-bff-svc,payment-process-svc` | service clients allowed to call |
| `IAM_STEP_UP_SIMULATED_CODE` | empty (refuse all) | demo code for the simulated verifier; compose sets `246810` |
| `IAM_STEP_UP_CHALLENGE_TTL` | 3m | time to pass a challenge |
| `IAM_STEP_UP_TOKEN_TTL` | 2m | time to use a passed step-up |
| `IAM_STEP_UP_MAX_ATTEMPTS` | 5 | wrong proofs before the lock |

Other settings under `horus.iam.step-up` (`rate-window`, `max-challenges-per-window`, `actions`, `methods`) default to 15 minutes, 10, the four actions above and `PASSKEY,SMS_OTP`.

## Run locally

```bash
mvn -B -ntp -pl services/iam verify          # unit, API and contract tests (Testcontainers PostgreSQL)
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
