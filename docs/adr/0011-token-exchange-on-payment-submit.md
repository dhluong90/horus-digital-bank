# ADR-0011: Token exchange on payment submit only, reads keep the on-behalf headers until a named follow-up

- Status: Accepted (product owner decision D-100, 12 Dec 2026, option C on #402)
- Date: 2026-12-12
- Deciders: product owner (decides), architecture (proposes), security review (reviews the implementation)
- Scope: `experience/payments-bff` (submit call), `process/payment-process` (token validation on start), `deploy/keycloak` (realm `horus-bank`, client `payments-bff-svc`, one new scope)
- Amends: D-021 (RFC 8693 token exchange at the BFF). Related: ADR-0001 (four-layer API), ADR-0010 (step-up), rule #48 (customer and service tokens are not interchangeable)

## Context

D-021 says the BFF uses RFC 8693 token exchange. The code does not. The payments BFF calls `payment-process` with its own client-credentials token (`payments-bff-svc`, scopes `svc:payment.start`, `svc:payment.read`, `svc:on-behalf`) and names the customer in `X-Customer-Id` and `X-Tenant-Id`. A compromised BFF, or a stolen `payments-bff-svc` credential, can therefore start a payment for any customer by writing another id. The decision log and the code disagree.

Starting a payment is the one call where this matters most: it creates a money-moving process. Reads leak data but move nothing, and there are more of them (balances, payment status, payees, across `payments-bff` and `customer-bff`), so moving all of them costs about 0.7 AI-days more.

## Options considered

| Option | Cost | Result |
|---|---|---|
| A. Keep headers, amend D-021 to match | about 0.2 AI-days | The impersonation risk stays. A bank security review will ask for the fix later at higher cost. |
| B. Exchange on every BFF call | about 1.5 AI-days | Cleanest end state, but the biggest change to M1 and it touches every read path. |
| **C. Exchange on payment submission only (chosen)** | about 1 AI-day (brief said 0.8; planned at 1 on the director's condition) | The risky call is fixed now. Reads keep the headers for a bounded time. |

## Decision

1. **Submit uses token exchange.** When the app submits a payment, the payments BFF exchanges the customer's access token (RFC 8693) for a short-lived token for the audience `payment-process` and calls `payment-process` with that token. The BFF's own `payments-bff-svc` token is not sent on this call.
2. **`payment-process` takes the customer from the verified token.** The customer id comes from the `customer_id` claim and the tenant from the `tenant_id` claim of the exchanged token. On this endpoint `X-Customer-Id` and `X-Tenant-Id` are not read; if present and different from the token, the request is refused with `403`.
3. **Async work keeps the process's own token.** After the start, the process calls `payments`, `customer` and `iam` with `payment-process-svc`. The customer is read from the stored command, which was taken from the verified token. The exchanged token is never stored, forwarded or put in an event.
4. **Reads keep the headers until the follow-up.** Balances, payment status, payee lists and the other read calls keep `payments-bff-svc` (or `customer-bff-svc`) with `svc:on-behalf` and the two headers, as today. A named follow-up issue (#456) moves them to token exchange. Until then the exchanged token inherits `svc:on-behalf`, `svc:payment.read`, `svc:payment.step-up` and `svc:payment.creditor.read` from the BFF client, so it also works on the step-up write and the unmasked creditor read of `payment-process` within its 60 s and its audience; removing that inheritance belongs to #456 (THREAT-MODEL R-01). **It must be finished before any bank pilot or any customer demo outside HORUS**; it is not parked.
5. **Fail closed.** If the exchange fails, nothing is started and the BFF never falls back to the service token (see Failure behaviour).

## Flow

```mermaid
sequenceDiagram
  autonumber
  participant App as Customer app
  participant BFF as payments-bff
  participant KC as Keycloak (realm horus-bank)
  participant PP as payment-process
  participant DB as payment_process DB
  App->>BFF: POST /v1/payments (customer token, Idempotency-Key)
  BFF->>BFF: validate customer token (iss, exp, aud payments-bff)
  BFF->>KC: token exchange (subject_token, audience payment-process, scope svc:payment.start)
  KC-->>BFF: exchanged token (aud payment-process, azp payments-bff-svc, 60 s)
  BFF->>PP: start payment (exchanged token, Idempotency-Key)
  PP->>PP: validate signature, iss, exp, aud, scope, azp, customer_id, tenant_id
  rect rgb(232, 245, 233)
    Note over PP,DB: one local transaction (idempotency record, process instance, audit, outbox)
    PP->>DB: insert
  end
  PP-->>BFF: 202 accepted
  BFF-->>App: 202 accepted
  Note over PP: async steps use payment-process-svc and the customer id stored from the verified token
```

The exchange call to Keycloak is made before any `payment-process` transaction opens. No database lock is held across it.

## Keycloak configuration for the demo realm

Feature: Keycloak standard token exchange (RFC 8693, internal-to-internal), enabled with the client attribute `standard.token.exchange.enabled=true` on `payments-bff-svc`. It needs a Keycloak release that ships standard token exchange (26.2 or later); the implementation issue confirms the image version in `deploy/` and pins it. This is the supported feature, not the legacy preview one.

| Item | Setting in `deploy/keycloak/horus-bank-realm.json` |
|---|---|
| Requesting client | `payments-bff-svc` (confidential, secret from `PAYMENTS_BFF_SVC_SECRET`); `standard.token.exchange.enabled=true`. It keeps its service account for reads. |
| Subject token | The customer's access token from `customer-pwa`. Its audience must list the requesting client, so the `bff-audience` scope gains an `aud-payments-bff-svc` audience mapper next to `aud-payments-bff`. |
| Audience | `payment-process` only. Requested with `audience=payment-process`; the existing `aud-payment-process` mapper adds it. |
| Scope | `svc:payment.start` only. `svc:payment.read`, `svc:on-behalf`, `svc:iam.write` and the customer and payments scopes are not granted on the exchanged token. The scope is requested explicitly and must be in `payments-bff-svc` optional or default scopes. |
| Claims kept | `sub`, `customer_id`, `tenant_id`, `azp`, `iss`. The user attribute mappers already on the customer token carry over. |
| TTL | 60 seconds. Set with the client attribute `access.token.lifespan=60` on `payments-bff-svc`; the realm default (`accessTokenLifespan` 900) is unchanged for other tokens. One submit uses one fresh token; the BFF does not cache it in M1. |
| Refresh | The exchange returns no refresh token (`requested_token_type` is access token). |

Why 60 seconds: the token is used once, immediately, and the process takes its own token for later steps. The limit also covers a retry of the same submit with the same `Idempotency-Key` (the BFF exchanges again for each attempt).

Load at 10x: exchange rate equals payment submit rate. At 10 submits/second that is 10 requests/second to the token endpoint, about 1 ms of CPU each on a small realm. This is far below what Keycloak handles, so no cache is needed. D-021's "cached per user and audience" applies when reads move over, where call volume is about 10 to 20 times higher.

## What `payment-process` validates

On the start endpoint, in this order, with one generic `401` for an invalid token and `403` for a valid token that may not do this:

| # | Check | Refusal |
|---|---|---|
| 1 | Signature (JWKS), `iss` is the realm, `exp` and `nbf` | 401 |
| 2 | `aud` contains `payment-process` | 401 |
| 3 | Scope contains `svc:payment.start` | 403 |
| 4 | `azp` is `payments-bff-svc` (configuration, not code) | 403 |
| 5 | Token is a customer token: has `sub`, `customer_id` and `tenant_id`; not a plain service token | 403 |
| 6 | `X-Customer-Id` and `X-Tenant-Id` absent, or equal to the token claims | 403 |
| 7 | Lifetime at most the configured ceiling (default 120 s): `exp - iat` | 401 |

The customer and tenant for the command come from claims `customer_id` and `tenant_id` only. The plain `payments-bff-svc` token is no longer accepted on the start endpoint (`svc:payment.start` is removed from its default scopes and given as an optional scope that only the exchange requests). The read endpoints are unchanged.

## Failure behaviour

| Failure | Behaviour |
|---|---|
| Customer token expired or invalid at the BFF | 401 to the app; the app refreshes its session. Nothing is exchanged. |
| Keycloak refuses the exchange (policy, scope, audience) | BFF answers 502 with a generic Problem Details body and logs the Keycloak error code; alert on the rate. No fallback to the service token. |
| Keycloak unreachable or slow | The BFF times out (connect 1 s, read 2 s), answers 503 with `Retry-After`. Nothing started; the app retries with the same `Idempotency-Key`. |
| `payment-process` refuses the token | 401 or 403 passes through as a generic error. Nothing started. |
| Replay of the same submit | Idempotent: `payment-process` returns the first result for the same key and customer. A new exchange per attempt is fine. |
| Exchanged token stolen | Usable for at most 60 s, for one audience and one scope, and only by a caller whose `azp` check passes at the target. The idempotency key limits it to one payment. |

Every refusal at `payment-process` writes an audit event with the reason, the `azp` and the customer id from the token (never the token).

## Header rule for reads until the follow-up

Until the follow-up is done, read calls from both BFFs keep `X-Customer-Id` and `X-Tenant-Id` with a service token holding `svc:on-behalf`, exactly as today. Three rules keep this bounded:

1. The BFF takes the customer only from the verified customer token, never from the request body or query.
2. No new endpoint may use the headers for a state-changing call; new writes use exchange.
3. The follow-up moves every read to exchange, removes `svc:on-behalf` from the BFF clients and deletes the header path in the services. Its acceptance test shows that a service token with a forged header can read nothing. It blocks any bank pilot and any customer demo outside HORUS, and is listed in the release checklist.

## Consequences

- Better: a compromised BFF can no longer start a payment for a customer who has no live session. A stolen BFF credential alone cannot start a payment at all.
- Better: D-021 and the code agree on the risky path, and the remaining gap is named, dated by a gate and tracked.
- Worse: the BFF depends on Keycloak for every submit (one extra hop, about 5 to 15 ms at p99 in the demo stack). Keycloak down means no payments start; reads still work.
- Worse: two ways to authenticate a BFF call exist in M1. This is the cost of option C and is why the follow-up has a hard gate.
- Risk: Keycloak's standard token exchange needs the subject token to list the requesting client in `aud`. A wrong audience mapper shows as `invalid_request` in the contract test, not in production.
- Cost: about 1 AI-day, in #455; the reads follow-up is #456.

## Verification the implementation must show

- Contract test (Spring Cloud Contract, as in ADR-0006): `payment-process` accepts an exchanged token with the right audience, scope and `azp`, and refuses each of the seven checks above.
- A unit test that `X-Customer-Id` is ignored or refused on start.
- `ci-local` passes, and the same flow works on the real stack (`tools/demo-m0.sh` or its successor) against the Keycloak realm import, with a decoded exchanged token showing `aud`, scope, `azp`, `exp - iat` 60.

## Implementation notes (#455)

What the real Keycloak 26.4.7 showed while this was built, and the decisions that follow. They refine the sections above; where they differ, these win.

1. **The audience must be a client.** Keycloak refuses `audience=payment-process` with `Audience not found` unless a client of that id exists. The realm gains a resource client `payment-process` (bearer only, no flows). The existing audience mapper on `svc:payment.start` still puts the audience in the token.
2. **Customer and tenant need the `tenant` scope.** The exchanged token is built for the requesting client, so the user-attribute mappers of the customer token do not carry over. `payments-bff-svc` holds the `tenant` scope (which maps `customer_id` and `tenant_id` from the user) as an optional scope, and the BFF asks for `svc:payment.start tenant`. The client's hard-coded `tenant_id` mapper gives the same value for the demo tenant; a bank with several tenants removes that mapper so the claim comes from the user.
3. **Least privilege is only partly in Keycloak.** Keycloak adds the default scopes of the requesting client to the exchanged token, whatever `scope` asks for. The exchanged token therefore also holds `svc:on-behalf`, `svc:payment.read` and the like, but its audience is `payment-process` only, so no other service accepts it. The control is in `payment-process`: the start call reads nothing from those scopes and takes the customer from the claims only. Until #456 an exchanged token (60 seconds) can also be used on the read calls of `payment-process` with the headers; this is part of the header residual risk in [THREAT-MODEL.md](../THREAT-MODEL.md). #456 removes `svc:on-behalf` from the BFF clients and closes it. `access.token.lifespan=60` on the client also shortens the BFF's service token to 60 seconds (it renews 20 seconds early).
4. **A service token may ask for the optional scope.** `client_credentials` for `payments-bff-svc` with `scope=svc:payment.start` returns a token that holds it. That token has no `customer_id`, so check 5 refuses it with `403 TOKEN_NOT_ALLOWED`, and it gets no engine role. Beyond roles, `/api/bpm/**` and `/bpm/**` refuse every bearer token (`HostSecurityConfiguration.sessionOnly`): only an operator session reaches the engine routes, so neither this token nor an exchanged token can start or read a process there. Tests: `TokenSeparationTest.anExchangedTokenCannotStartOrReadAnEngineProcessDirectly`, `TokenSeparationTest.theBffServiceTokenHasNoEngineRoleAndTheCallerIsTheCustomerInTheHeader`, `TokenSeparationTest.aServiceTokenThatAsksForTheOptionalStartScopeCannotStartAPaymentForAnyoneInAHeader` and `tools/smoke.sh` step 7.
5. **Single-use `jti`.** Table `prc_start_token_jti` (primary key tenant and jti, V9). A token is marked used before the payment starts, so a replay is `401 TOKEN_INVALID` under a new `Idempotency-Key` too. A refusal by checks 4 to 7 does not mark it. The mark is kept until the token's expiry plus 60 seconds and removed by the next insert. A retry of the same submit exchanges again, so it has a new `jti` and the idempotency record answers it.
6. **Refusals are audited.** Table `prc_start_token_refusal` (append-only by trigger) keeps the reason, `azp`, customer id and `jti`, never the token. Settings: `payment-process.start-token.allowed-azp`, `max-lifetime` (120 s) and `retention-skew` (at least 120 s, above the 60 s validator skew; a smaller value fails at startup).
7. **Step-up claims do not carry into the exchanged token.** ADR-0010's step-up is a one-time iam token the customer sends in the body of the step-up call, bound to the exact amount and payee. It is not an access-token claim, and the customer token has no `acr`, `amr` or `auth_time` claim for the exchange to copy. The exchanged token states who the customer is and nothing about how strongly they signed in, and the start reads no such claim. Whether a payment needs step-up is decided by the process rules (`pay-step-up`). Test: `StepUpWaitFlowTest.aTokenClaimingAStrongSignInDoesNotSkipTheStepUpOfS1000`.
8. **The step-up submit gets its own scope.** `POST /process/v1/payments/{id}/step-up` used `svc:payment.start`. That scope is now optional and meant for the exchange only, so the step-up call uses a new default scope `svc:payment.step-up` of `payments-bff-svc`, with the on-behalf headers as before (until #456).
9. **BFF behaviour.** `payments-bff.token-exchange` holds the audience, the scope, the timeouts (1 s connect, 2 s read) and the `Retry-After` (2 s). No retry, no cache. Refused is `502`, unreachable or slow is `503` with `Retry-After`, in both cases with the generic `SERVICE_UNAVAILABLE` problem. The keycloak error code goes to the log; the subject token and the exchanged token never do.

### State-changing calls that still name the customer in headers (the work of #456)

| Caller to callee | Call | Note |
|---|---|---|
| payments-bff to payment-process | `POST /process/v1/payments/{id}/step-up` | scope `svc:payment.step-up` |
| payments-bff to iam | `POST /api/v1/step-ups`, `POST /api/v1/step-ups/{id}/verify` | scope `svc:iam.write` |
| payments-bff to payments | `POST /api/v1/proxy-lookups`, `POST /api/v1/proxy-lookups/{id}:confirm`, `POST` and `DELETE /api/v1/proxy-registrations` | |
| payments-bff to customer | `POST /api/v1/parties/{id}/payees`, `POST .../payees/{id}:rename`, `DELETE .../payees/{id}` | |
| customer-bff to payments | `POST /api/v1/accounts/balances:query` | a read in effect (POST for the body) |

Calls made by a service with its own token on a customer's behalf after the start (payment-process to payments, customer and iam; payments to customer and iam to consume a step-up; customer to iam) are the design of decision 3 and are not part of #456. Reads from both BFFs are listed in #456.
