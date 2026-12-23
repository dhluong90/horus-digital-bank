# mTLS between services and network policy

Calls between services use mutual TLS: the caller proves who it is with a certificate, and the callee proves the same to the caller. A service token is still required on every call.

## Design

| Choice | Decision |
|---|---|
| Where TLS ends | In the service. The JVM does it, with no sidecar and no mesh. Fewer moving parts to install on a customer's cluster, and the same image runs in every environment. |
| Server side | `common-web` adds a second Tomcat port when `horus.mtls.enabled` is true (`HORUS_MTLS_*`). It requires a client certificate signed by the CA in the trust store. The main port is unchanged: probes, the operator API and the PWA keep using it. |
| Client side | No code. The JDK HTTP client reads the JVM default key store and trust store, which `JAVA_TOOL_OPTIONS` sets (`javax.net.ssl.*`). Every outgoing HTTPS call from that JVM presents the service's own certificate and trusts only the bank's CA. Because the trust store holds only that CA, a service with this setting does not trust public certificate authorities; add them to the trust store if a service must call a public HTTPS endpoint. |
| Names | Each certificate has the service name as subject alternative name (`payments`, `payment-process`, ...), so the caller checks it is talking to the right service. |
| Kubernetes | `deploy/helm/horus-service` is one chart, one release per service, values in `deploy/helm/values/<service>.yaml`. Each release has a default-deny ingress `NetworkPolicy`; `networkPolicy.allowedCallers` may reach the mTLS port, `networkPolicy.allowedPlainCallers` the plain port. |

Ports: `payments` 8443 (plain 8082), `payment-process` 8444 (plain 8081), `ledger` 8445 (plain 8083).

Who may call (taken from `deploy/compose.yml`):

| Service | mTLS port, callers | Plain port, callers |
|---|---|---|
| payments | customer-bff, payments-bff, payment-process | back-office (operator API) |
| payment-process | payments-bff | none |
| ledger | customer-bff, payments-bff, payment-process (the list of the issue; no service calls the ledger yet) | none |

## Compose demo

`make demo` and `make demo-up` run `tools/gen-dev-mtls-certs.sh`. It writes a throwaway CA and one certificate per service to `deploy/compose/tls/` (git-ignored). Each container mounts only its own folder, read-only. The CA key stays outside every container.

```
tools/gen-dev-mtls-certs.sh           # create what is missing
tools/gen-dev-mtls-certs.sh --force   # new CA and certificates; then `docker compose ... up -d --force-recreate`
```

Prove it from inside a container (`customer-bff` is an allowed caller; the image has `openssl`). The PEM files are made from the mounted stores:

```
docker compose -f deploy/compose.yml -f deploy/compose.operator-port.yml exec -T customer-bff sh -c '
cd /tmp; P=horus-dev-mtls
openssl pkcs12 -in /run/horus/tls/truststore.p12 -nokeys -passin pass:$P -out ca.pem
openssl pkcs12 -in /run/horus/tls/keystore.p12 -clcerts -nokeys -passin pass:$P -out c.pem
openssl pkcs12 -in /run/horus/tls/keystore.p12 -nocerts -nodes -passin pass:$P -out c.key
REQ="GET /api/v1/ping HTTP/1.1\r\nHost: payments\r\nConnection: close\r\n\r\n"
S="openssl s_client -connect payments:8443 -servername payments -CAfile ca.pem -verify_return_error -quiet"
printf "$REQ" | $S 2>&1 | grep -E "HTTP/|alert"                         # no certificate: refused
printf "$REQ" | $S -cert c.pem -key c.key 2>&1 | grep -E "HTTP/|alert"   # own certificate: answered
rm -f c.key'
```

Expected: the first call prints `tlsv13 alert certificate required` and no HTTP line. The second prints `HTTP/1.1 401` with the problem body `A valid token is required.`: the TLS layer let the caller in, and the service then asks for the token, as it does for every call. A self-signed certificate gets `alert certificate unknown`.

## Kubernetes

1. Issue one certificate per service from the bank's PKI or cert-manager, with the service name as SAN and both `serverAuth` and `clientAuth` usage.
2. Create a Secret per service named in `mtls.secretName` with `keystore.p12`, `truststore.p12` and `password`. Do not create it from the dev certificates.
3. `helm install payments deploy/helm/horus-service -f deploy/helm/values/payments.yaml --set image.repository=... --set image.tag=...`
4. The cluster's network plugin must enforce `NetworkPolicy` (Calico, Cilium and most managed offerings do). Without it the policy is accepted and ignored.

Check the charts without a cluster:

```
helm lint deploy/helm/horus-service -f deploy/helm/values/payments.yaml --set image.repository=r/payments --set image.tag=1.0.0
helm template payments deploy/helm/horus-service -f deploy/helm/values/payments.yaml --set image.repository=r/payments --set image.tag=1.0.0 | kubeconform -strict -summary
```

To show the refusal in a cluster: run a pod that is not on the list (`kubectl run probe --image=busybox -it --rm -- wget -T 3 -O - http://payments:8443`); it times out, and the same command from a `customer-bff` pod reaches the handshake.

## Not in this change

- The guard that refuses dev certificates under a prod profile belongs in `common-web` next to the production secret guard of #568, which is not merged. Add it there: refuse to start when the profile is `prod` and the CA in the trust store has the subject `HORUS dev mTLS CA`.
- Egress policies, automatic certificate reload, and the client secret rotation runbook of #129 acceptance item 3.
