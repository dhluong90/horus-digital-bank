# Runbook: rotate service client secrets and mTLS certificates

For the operator of a HORUS digital bank installation. Covers the Keycloak secrets of the service clients (`customer-bff-svc`, `payments-bff-svc`, `payment-process-svc`, `payments-svc`) and the mTLS certificates of the services ([design](../how-to/mtls-and-network-policy.md)).

Every procedure has the same order, so no call is refused: **add the new one, roll it out, check, then remove the old one.** To go back, see Rollback in each part.

| What | When | Who |
|---|---|---|
| Service client secret | every 90 days, and at once if it leaked | platform operator |
| Service certificate | renew when 30 days are left (`tools/check-mtls-expiry.sh`); dev certificates last 365 days | platform operator |
| CA | before it expires, and at once if a service key leaked (there is no revocation list; see 2.4) | platform operator with the security reviewer |

The commands below were run on the compose stack (`make demo-up`). The Kubernetes lines were not run here, because there is no cluster in this repository's CI; they are the standard `kubectl` equivalents.

**Downtime.** In compose each service has one container, so the service you roll restarts for about a minute and calls through it fail meanwhile; do it outside the payment peak. In Kubernetes the charts run two replicas with a PodDisruptionBudget, so a rolling update refuses no call.

## 1. Keycloak service client secrets

Keycloak keeps the previous secret valid after a new one is made, but only when its *client secret rotation* policy is on. Both parts are needed.

### 1.0 Once per installation

Compose (demo): Keycloak must start with the feature, then the policy is set.

```
docker compose -f deploy/compose.yml -f deploy/compose.operator-port.yml -f deploy/compose.rotation.yml up -d --no-deps keycloak
tools/rotate-service-client-secret.sh policy
```

Expected: `policy set: a new secret keeps the previous one valid for 3 days`. The policy makes every confidential client keep its previous secret for 3 days (`rotated-expiration-period` 259200 s).

A bank's Keycloak: start it with `--features=client-secret-rotation` and import the same profile and policy (`tools/rotate-service-client-secret.sh policy` shows the two calls).

### 1.1 Rotate one client (example `payments-bff-svc`)

| Step | Command | Expected |
|---|---|---|
| 1. Add the new secret | `tools/rotate-service-client-secret.sh new payments-bff-svc` | `new secret made and written to deploy/.env (PAYMENTS_BFF_SVC_SECRET); the previous one is kept in deploy/.env.PAYMENTS_BFF_SVC_SECRET.previous and stays valid.` |
| 2. Both work | `tools/rotate-service-client-secret.sh check payments-bff-svc` | `new secret: HTTP 200` and `previous secret: HTTP 200`. Stop if the previous says 401: the policy is not on (1.0). |
| 3. Roll out the caller | `docker compose -f deploy/compose.yml -f deploy/compose.operator-port.yml up -d --no-deps --force-recreate --wait payments-bff` | `Container ... Healthy` |
| 4. Verify | `tools/rotate-service-client-secret.sh verify payments-bff-svc` | `GET /v1/accounts ... HTTP 200`, `GET /v1/payments/pmt_unknown ... HTTP 422`, `client login errors ... 0` |
| 5. Remove the old secret | `tools/rotate-service-client-secret.sh finish payments-bff-svc` | `previous secret removed`; `check` now shows `previous secret: HTTP 401` |

The caller reads its secret only at start, so step 3 is what switches it. Between steps 1 and 3 the running caller still uses the old secret, which stays valid, so nothing fails. The secret to caller mapping is in the script (`customer-bff-svc` to `customer-bff`, `payments-bff-svc` to `payments-bff`, `payment-process-svc` to `payment-process`, `payments-svc` to `payments`).

Note for `payment-process-svc` and `payments-svc`: their token is fetched on the payment path, so after step 3 also run one payment (`tools/smoke.sh` on a fresh stack, or any payment of the demo) and repeat the `client login errors` line of step 4 with `SINCE=10m`.

If you reach the Keycloak console of a bank installation instead of the script: Clients, the client, Credentials, Regenerate secret; the previous secret is shown under "rotated secret" and is removed there.

Kubernetes (not run here): put the new value in the Secret named in `envFromSecrets`, then `kubectl rollout restart deployment/payments-bff` and `kubectl rollout status deployment/payments-bff`; remove the old secret in Keycloak only when the rollout is finished.

### 1.2 Rollback

- Before step 5 (the old secret is still valid): put the old value back and roll the caller again: `tools/rotate-service-client-secret.sh rollback payments-bff-svc`, then the step 3 command. Kubernetes: `kubectl rollout undo deployment/payments-bff`.
- After step 5: the same `rollback` command sets the old secret again in Keycloak and in `deploy/.env`; then roll the caller. Expected: `check` shows `HTTP 200` for the restored secret.
- If a secret leaked: do not wait 3 days. Run steps 1 to 4, then step 5 at once, and then look for use of the old secret in the Keycloak log (`CLIENT_LOGIN_ERROR` for the client, and the events of the realm).

Dry run recorded on the stack: new and previous secret both `HTTP 200` after step 1; after step 5 the previous secret `HTTP 401`; the rollback after step 5 gave `HTTP 200` for the restored secret.

## 2. mTLS certificates

Certificates carry the service name (`payments`, `payment-process`, ...). A service accepts a caller only when the certificate chains to the trusted CA **and** its name is in `HORUS_MTLS_ALLOWED_CALLERS`. The password of the stores is the file `password` in the mounted folder; it is never in an environment variable or in the logs.

Compose here uses `tools/gen-dev-mtls-certs.sh` (dev certificates in `deploy/compose/tls/`). A bank issues the same files from its PKI or cert-manager and mounts them as the Secret named in `mtls.secretName`; then replace "run the script" by "issue the certificate" and "restart" by `kubectl rollout restart`.

Before any certificate change, copy the folder: `cp -R deploy/compose/tls deploy/compose/tls.backup` (Kubernetes: keep the old Secret manifest). Roll services one at a time, the same command each time (example for the four compose services):

```
for s in payment-process payments payments-bff customer-bff; do
  docker compose -f deploy/compose.yml -f deploy/compose.operator-port.yml up -d --no-deps --force-recreate --wait $s
done
```

After the edge gateway has talked to a recreated BFF, a slow machine can answer one `504`; repeat the call.

### 2.1 Monitor expiry

```
tools/check-mtls-expiry.sh                       # compose: every dev certificate; exits 1 when one expires within WARN_DAYS (default 30)
```

Output: `ok (more than 30 days) deploy/compose/tls/payments/keystore.p12  until Dec 23 00:42:38 2027 GMT`. Run it from the scheduler of the bank and alert on a non-zero exit.

Kubernetes: save the Secret to a file and give it to the same script: `kubectl get secret payments-mtls -o jsonpath='{.data.keystore\.p12}' | base64 -d > /tmp/payments.p12; MTLS_STORE_PASSWORD=$(kubectl get secret payments-mtls -o jsonpath='{.data.password}' | base64 -d) tools/check-mtls-expiry.sh /tmp/payments.p12`. With cert-manager, alert on `certmanager_certificate_expiration_timestamp_seconds` instead.

### 2.2 Renew one service certificate (same CA)

| Step | Command | Expected |
|---|---|---|
| 1. Add | `tools/gen-dev-mtls-certs.sh --renew payments-bff` | `payments-bff: new certificate, same CA; restart payments-bff to use it` |
| 2. Roll out | the `up -d --no-deps --force-recreate --wait payments-bff` command | `Healthy` |
| 3. Verify | `tools/prove-mtls.sh` | eight `PASS` lines |

The CA did not change, so the old certificate still works until the restart: no call is refused. Rollback: restore the previous `deploy/compose/tls/payments-bff/keystore.p12` from your backup and roll again. Keep a copy of the folder before step 1.

### 2.3 Replace the CA (overlap)

Both CAs are trusted during the move, so services on the old and the new certificate can talk to each other. Do not skip a step, and roll every service after each one.

| Step | Command | Roll all services | Verify |
|---|---|---|---|
| 1. Trust both | `tools/gen-dev-mtls-certs.sh --new-ca` | yes | `tools/prove-mtls.sh` all `PASS` |
| 2. New certificates | `tools/gen-dev-mtls-certs.sh --promote` | yes | `tools/prove-mtls.sh` all `PASS` |
| 3. Drop the old CA | `tools/gen-dev-mtls-certs.sh --drop-old` | yes | `tools/prove-mtls.sh` all `PASS` |

Rollback: after step 1 or 2 run nothing new and restore the saved `deploy/compose/tls/` folder, then roll all services; the old CA is still trusted. After step 3 the old CA is gone: restore the saved folder, which holds the old CA key and certificates, and roll all services; then start again.

Dry run recorded on the stack: all three steps, with all four services rolled after each, ended with the eight `PASS` lines of `tools/prove-mtls.sh`.

### 2.4 A service key leaked

A service certificate cannot be revoked on its own: the services check the CA and the name, not a revocation list. The leaked certificate stops working when the CA that signed it is no longer trusted. Until then, the name is the block. So:

1. Block the name at once. Remove the leaked service's name from `HORUS_MTLS_ALLOWED_CALLERS` of every service that lists it, and roll those services. Compose: edit `deploy/compose.yml`, then `docker compose -f deploy/compose.yml up -d payments payment-process`. Kubernetes: remove it from `networkPolicy.allowedCallers` of each chart and `helm upgrade`; that closes the network policy and the name list together. Verify: a call with the leaked certificate gets 403 `PEER_NOT_ALLOWED`, and the service log shows `mTLS peer refused`. The real service is refused too, so its features stop until step 6.
2. Keep the network closed: the network policy still limits who can connect (in Kubernetes, restrict the pod's namespace and review who can create pods).
3. Replace the CA with 2.3, steps 1 to 3 back to back. Step 3 is the revocation.
4. Destroy every copy of the old stores, because they hold the leaked key and the old CA key: `rm -rf deploy/compose/tls.backup`, and any other copy taken before or during 2.3. Kubernetes: delete the old Secret manifests and the old Secret versions in the vault. The rollback of 2.3 is no longer possible after this; that is intended.
5. Rotate the Keycloak secret of the same service (part 1, with step 5 at once): a certificate alone is not enough to call a service, the caller also needs a token, but treat both as exposed.
6. Put the name back in `HORUS_MTLS_ALLOWED_CALLERS` (Kubernetes: `networkPolicy.allowedCallers`) and roll the same services. Verify: `tools/prove-mtls.sh` all `PASS`.
7. Prove the leaked key is refused: present the old key store to `payments:8443` from a container. Recorded on the stack after step 3: `alert certificate unknown`, no HTTP answer.
8. Record the time, the service and the steps in the incident log.

For a bank installation, prefer short-lived certificates from cert-manager (days, not a year), so a leaked key expires soon even before step 3.
