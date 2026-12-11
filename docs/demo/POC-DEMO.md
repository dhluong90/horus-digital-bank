# POC demo: five minutes, one transfer

Satish Kumar moves S$200 from Everyday to Savings, watches the status, sees both balances move, hits a limit the rule engine enforces, and the operator opens the instance in the cockpit.

## Before you start

| Item | Value |
|---|---|
| Tools | JDK 25, Maven 3.9, Node 22, Docker with Compose v2, `curl`, `jq` |
| Start | `make demo` from a fresh clone. Takes about 5 minutes the first time (images, jars, PWA bundle) |
| Ready when | `docker compose -f deploy/compose.yml ps` shows every container `healthy` and the last lines of `make demo` start with `OK:` |
| PWA | http://localhost:8080 (one origin: PWA and API, through the edge; published on 127.0.0.1 only, so only this laptop can reach it) |
| Sign-in | user `satish`, password `Satish-demo-1` (demo only; override with `DEMO_USER_PASSWORD` in a git-ignored `.env`) |
| Second customer | user `rohan`, password `Rohan-demo-1` (demo only; override with `DEMO_USER2_PASSWORD`), Rohan Nair (C-1002), for cross-customer checks |
| Keycloak admin | http://localhost:8180, user `admin`, password `admin-demo` (`KEYCLOAK_ADMIN_PASSWORD`) |
| Engine cockpit | http://127.0.0.1:8081/bpm/cockpit/ , operator `ops` (read-only), or `maker` and `checker` to change a rule, password `ops-demo-1` for all three (`HORUS_DEMO_PASSWORD`, dev profile only). Published on the laptop loopback only; the edge never routes it |
| Seed | Satish Kumar (C-1001): Everyday ...0001 S$5,000.00, Savings ...0002 S$10,000.00 |
| Reset | After changing the limit or any seeded rule set run `make demo-reset`: the rule set is published once per database, so a reused volume keeps the old version. `make demo-reset` drops every volume and starts again from the seed (about 2 minutes with images cached) |

## Script

| Step | Do | You see |
|---|---|---|
| 1. Sign in | Open http://localhost:8080. Enter `satish` and `Satish-demo-1`. | Home screen. A wrong password shows an error and no session. |
| 2. Balances | Read the Home screen. | Everyday S$5,000.00 and Savings S$10,000.00. |
| 3. Transfer | Tap Transfer. From Everyday, to Savings, amount 200.00, then Review and Confirm. | Review shows fee S$0.00. Confirm returns at once; the screen shows "Sending". |
| 4. Status | Wait about a second. | The receipt appears, pushed from the server (no refresh). It carries the payment reference. |
| 5. Balances move | Go back to Home. | Everyday S$4,800.00, Savings S$10,200.00. |
| 6. Control proof | Transfer S$3,500.00, which takes the day's total above the S$3,000.00 daily limit of the `pay-limits` rule. | The app shows "Over your daily limit", how much is left today, when the limit resets, and "Your money was not moved". Balances unchanged. |
| 7. Cockpit | Follow "Open an instance in the cockpit" below. | The payment-order diagram of that transfer with a tick on every step it passed. The S$3,500.00 transfer shows the tick on "Reject the order (limit)" and not on "Place a hold". |
| 8. Change the limit live | Follow "Change the limit live" below, then send S$3,500.00 again. | The transfer completes: the new version 2 of `pay-limits` applies to the next payment with no deploy and no restart. The cockpit decision log shows version 2 for it. |

Do not stop the core mock (the ledger) between the hold and the capture of a transfer. In the POC nothing releases the hold if the capture then fails, so the funds stay held until an operator releases them. Compensation (release the hold, then reject) comes in the MVP.

Sessions: the access token lasts 15 minutes. customer-bff renews it with the refresh token when it is within 2 minutes of expiry (`SESSION_REFRESH_MARGIN`), so a demo longer than 15 minutes keeps working. If the refresh is refused (the Keycloak session ended), the app returns to the log-in screen with "Your session has ended".

Note on step 6: the limit check runs before the hold on funds, so the rejection reason is the limit, not the balance. The limit is S$3,000.00 per day (Satish holds S$4,800.00 after step 5, so his balance would cover S$3,500.00: only the limit stops it) (rule `LIM-INT-DAILY` in `process/payment-process/src/main/resources/rules/pay-limits.yaml`; a business owner changes it through the rule engine, not in code).

## Change the limit live

The daily limit is the rule set `pay-limits` in the Rule Engine, so changing it is a rule change with maker-checker, not a deploy. Two cockpit users exist on the dev profile only, both with the `HORUS_DEMO_PASSWORD` (default `ops-demo-1`): `maker` may draft and ask to publish, `checker` may approve. Nobody approves their own change, so one user cannot do it alone. `ops` stays read-only.

1. Sign in at http://127.0.0.1:8081/login as `maker`, open `http://127.0.0.1:8081/bpm/cockpit/#/rules` and the rule set `pay-limits`.
2. Create a new draft from version 1. In the draft, change the condition of rule `LIM-INT-DAILY` to `> 5000 SGD` and its output `dailyLimit` to `5000 SGD` (also on `LIM-DEFAULT`), so the over-limit screen quotes the same number. Save, then request publication.
3. Sign out. Sign in as `checker`, open the pending approval of `pay-limits` version 2, read the diff and approve it. Version 2 is in force at once and version 1 is retired.
4. Send S$3,500.00 from Everyday to Savings again. It completes; Everyday is now S$1,300.00.
5. As `ops` or `checker`, open `#/decisions`: the decision of that payment names `pay-limits` version 2, and the payment case keeps `limitDecision.ruleSetVersion: 2`.

To start again from version 1 run `make demo-reset`. A host that does not turn on `authoring.cockpit-drafts` has no drafting in the cockpit; the demo host sets it in `application-dev.yml`.

## Open an instance in the cockpit

The cockpit is the HORUS engine cockpit (static assets served by payment-process, Process Engine 1.0.0). Its pages are `#/home`, `#/rules`, `#/decisions`, `#/processes` and `#/incidents`; one instance is `#/instances/<instanceId>`.

1. Run a transfer in the app (or `tools/smoke.sh`).
2. Find the engine instance id of the payment (the `instance_id` of the payment case):
   ```bash
   docker compose -f deploy/compose.yml exec -T postgres psql -U postgres -d payment_process \
     -c "select payment_id, status, reason_code, instance_id from payment_process.prc_payment_case order by created_at"
   ```
3. Sign in at http://127.0.0.1:8081/login as `ops` / `ops-demo-1`.
4. Open `http://127.0.0.1:8081/bpm/cockpit/#/instances/<instanceId>`, for example `http://127.0.0.1:8081/bpm/cockpit/#/instances/01M8CG5948GNR5T9KDY1XDMYJF` for the S$200.00 transfer of the demo run.

The same steps, scripted with Playwright at 1440x900 (what produced the images):

```bash
NODE_PATH=channels/customer-web/node_modules node tools/cockpit-screenshot.cjs <instanceId> docs/demo/img/cockpit-instance.png
```

![Completed transfer of S$200.00 in the cockpit](img/cockpit-instance.png)
![Rejected transfer of S$3,500.00: the limit branch](img/cockpit-instance-rejected.png)

What the cockpit shows today, and what it does not: the instance page draws the process with the steps passed. Its status badge says "Completed" for the rejected payment as well, because the process ended; the payment's own status (REJECTED, LIMIT_EXCEEDED) is on the payment, in the app and in the API. The page does not list the limit decision per step. The Decisions page (marked Preview) searches the logged `pay-limits` decisions by rule set and month.

## Same journey with curl

```bash
TOKEN=$(curl -s localhost:8180/realms/horus-bank/protocol/openid-connect/token \
  -d grant_type=password -d client_id=customer-bff -d client_secret=horus-customer-bff-demo \
  -d username=satish -d password=Satish-demo-1 | jq -r .access_token)
curl -s -H "Authorization: Bearer $TOKEN" localhost:8080/v1/accounts | jq     # 200
curl -s -o /dev/null -w '%{http_code}\n' localhost:8080/v1/accounts            # 401, no token
```

## Identity in this stack

- Realm `horus-bank`, imported from `deploy/keycloak/horus-bank-realm.json` at start.
- In the POC, `customer-bff` signs Satish in server-side (`POST /v1/sessions`, client `customer-bff`, direct grant), stores the tokens in the Redis session and sets the cookie `hb_session`. `payments-bff` reads that session read-only. The browser never holds a token.
- Token claims: `tenant_id` (`bank-a`, the only source of tenant), `scope` (`accounts:read activity:read payees:read payees:write payments:read payments:write payment-controls:write`), `aud` (`customer-bff`, `payments-bff`).
- Client `customer-pwa` (public, PKCE) is imported and unused until sign-in moves to `iam` in the MVP. Client `services` (client credentials) is for service-to-service calls.
- The edge answers 401 without a valid bearer token or session cookie, except for the PWA files, health probes and `POST /v1/sessions`. The BFFs validate again.

## Clean up

`docker compose -f deploy/compose.yml down` stops the stack and keeps data. `make demo-reset` wipes and re-seeds.
