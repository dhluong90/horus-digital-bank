# POC demo: five minutes, one transfer

Alice Tan moves S$200 from Everyday to Savings, watches the status, sees both balances move, hits a limit the rule engine enforces, and the operator opens the instance in the cockpit.

## Before you start

| Item | Value |
|---|---|
| Tools | JDK 25, Maven 3.9, Node 22, Docker with Compose v2, `curl`, `jq` |
| Start | `make demo` from a fresh clone. Takes about 5 minutes the first time (images, jars, PWA bundle) |
| Ready when | `docker compose -f deploy/compose.yml ps` shows every container `healthy` and the last lines of `make demo` start with `OK:` |
| PWA | http://localhost:8080 (one origin: PWA and API, through the edge) |
| Sign-in | user `alice`, password `Alice-demo-1` (demo only; override with `DEMO_USER_PASSWORD` in a git-ignored `.env`) |
| Keycloak admin | http://localhost:8180, user `admin`, password `admin-demo` (`KEYCLOAK_ADMIN_PASSWORD`) |
| Engine cockpit | http://localhost:8081/process/v1/cockpit/ (published on the laptop only for the demo; the edge never routes it) |
| Seed | Alice Tan (C-1001): Everyday ...0001 S$5,000.00, Savings ...0002 S$10,000.00 |
| Reset | `make demo-reset` drops every volume and starts again from the seed (about 2 minutes with images cached) |

## Script

| Step | Do | You see |
|---|---|---|
| 1. Sign in | Open http://localhost:8080. Enter `alice` and `Alice-demo-1`. | Home screen. A wrong password shows an error and no session. |
| 2. Balances | Read the Home screen. | Everyday S$5,000.00 and Savings S$10,000.00. |
| 3. Transfer | Tap Transfer. From Everyday, to Savings, amount 200.00, then Review and Confirm. | Review shows fee S$0.00. Confirm returns at once; the screen shows "Sending". |
| 4. Status | Wait about a second. | The receipt appears, pushed from the server (no refresh). It carries the payment reference. |
| 5. Balances move | Go back to Home. | Everyday S$4,800.00, Savings S$10,200.00. |
| 6. Control proof | Transfer S$3,500.00, which takes the day's total above the S$3,000.00 daily limit of the `pay-limits` rule. | The app shows "Over your daily limit" and "Your money was not moved". Balances unchanged. |
| 7. Cockpit | Open the engine cockpit, find the instance by the reference from step 4. | Instance ended, each step with its rule decision; the rejected payment from step 6 shows the `pay-limits` decision that stopped it. |

Note on step 6: the limit check runs before the hold on funds, so the rejection reason is the limit, not the balance. The limit is S$3,000.00 per day (Alice holds S$4,800.00 after step 5, so her balance would cover S$3,500.00: only the limit stops it) (rule `LIM-INT-DAILY` in `process/payment-process/src/main/resources/rules/pay-limits.yaml`; a business owner changes it through the rule engine, not in code).

## Same journey with curl

```bash
TOKEN=$(curl -s localhost:8180/realms/horus-bank/protocol/openid-connect/token \
  -d grant_type=password -d client_id=customer-bff -d client_secret=horus-customer-bff-demo \
  -d username=alice -d password=Alice-demo-1 | jq -r .access_token)
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/v1/accounts | jq     # 200
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/v1/accounts            # 401, no token
```

## Identity in this stack

- Realm `horus-bank`, imported from `deploy/keycloak/horus-bank-realm.json` at start.
- In the POC, `customer-bff` signs Alice in server-side (`POST /v1/sessions`, client `customer-bff`, direct grant), stores the tokens in the Redis session and sets the cookie `hb_session`. `payments-bff` reads that session read-only. The browser never holds a token.
- Token claims: `tenant_id` (`bank-a`, the only source of tenant), `scope` (`accounts:read activity:read payees:read payees:write payments:read payments:write payment-controls:write`), `aud` (`customer-bff`, `payments-bff`).
- Client `customer-pwa` (public, PKCE) is imported and unused until sign-in moves to `iam` in the MVP. Client `services` (client credentials) is for service-to-service calls.
- The edge answers 401 without a valid bearer token or session cookie, except for the PWA files, health probes and `POST /v1/sessions`. The BFFs validate again.

## Clean up

`docker compose -f deploy/compose.yml down` stops the stack and keeps data. `make demo-reset` wipes and re-seeds.
