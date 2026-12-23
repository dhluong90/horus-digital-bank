# mTLS between services and network policy

Calls between services use mutual TLS: the caller proves who it is with a certificate, and the callee proves the same to the caller. A service token is still required on every call. Changing secrets and certificates: [runbook](../runbooks/rotate-service-secrets-and-certificates.md).

Prerequisites for `make demo` and `make demo-up`: `openssl` and `keytool` (part of the JDK) on the PATH, next to the tools the README lists. The make target stops with a message when one is missing.

## Design

| Choice | Decision |
|---|---|
| Where TLS ends | In the service. The JVM does it, with no sidecar and no mesh: fewer moving parts to install on a customer's cluster, and the same image runs in every environment. |
| Server side | `common-web` adds a second Tomcat port when `horus.mtls.port` is set (`HORUS_MTLS_*`). The handshake requires a client certificate signed by the CA in the trust store. A filter then checks the certificate's name (SAN or CN) against `horus.mtls.allowed-callers`; an empty or missing list refuses every call (403 `PEER_NOT_ALLOWED`). Holding a certificate of the same CA is not enough. |
| Client side | No change in the adapters. When `horus.mtls.enabled` is true, `common-web` sets the JVM default SSL context before any HTTP client is built: this service's key store for its own certificate, and a trust store that merges the JVM's CAs with the service CA. So the JDK HTTP client presents the certificate to the services, and an HTTPS Keycloak or bank endpoint with a public CA keeps working. |
| Secrets | The store password is a file (`HORUS_MTLS_PASSWORD_FILE`) in the mounted secret. It is in no environment variable and no JVM option, so neither the JVM nor the container runtime echoes it to the logs. |
| Plain port | The main port stays for probes, the operator console and the laptop's published ports. In compose, `HORUS_MTLS_PLAIN_ALLOWED_SOURCES` lets only loopback (the health check) and the `ops` network (`10.250.77.0/24`: back-office and the host's published ports) use it; a peer on the default network gets 403 `PLAIN_PORT_RESTRICTED` and must use the mTLS port. An empty or missing list means loopback only (fail closed). In Kubernetes the network policy limits the port, and each chart with an mTLS port must also set `mtls.plainAllowedSources` (the node network the probes come from and, for `payments`, the pods of `back-office`); the chart refuses to render without it. |
| Kubernetes | One library chart, `deploy/helm/horus-service` (own semver, no release of its own), and a thin chart per service next to the service (`services/payments/deploy/helm`, ...). Each has its own name, version, appVersion, pinned dependency on the library and its values. `deploy/helm/namespace-baseline` is installed once per namespace. |

Ports: `payments` 8443 (plain 8082), `payment-process` 8444 (plain 8081), `ledger` 8445 (plain 8083).

Who may call (taken from `deploy/compose.yml`; the Helm values and the compose `HORUS_MTLS_ALLOWED_CALLERS` use the same lists):

| Service | mTLS port, callers | Plain port, callers |
|---|---|---|
| payments | customer-bff, payments-bff, payment-process | back-office (operator API) |
| payment-process | payments-bff | none, only the laptop's published port in the demo |
| ledger | none: no service calls the ledger today, so its mTLS port refuses every call (add a caller as the comment in its `values.yaml` says) | none |

## Compose demo

`make demo` and `make demo-up` run `tools/gen-dev-mtls-certs.sh`. It writes a throwaway CA and one certificate per service to `deploy/compose/tls/` (git-ignored). Each container mounts only its own folder, read-only. The CA keys stay outside every container.

```
tools/gen-dev-mtls-certs.sh           # create what is missing
tools/gen-dev-mtls-certs.sh --force   # new CA and certificates; then recreate the services
tools/prove-mtls.sh                   # the proof below, from inside the containers
```

`tools/prove-mtls.sh` prints one line per check:

```
PASS  no client certificate is refused in the handshake
PASS  a self-signed certificate is refused in the handshake
PASS  payments-bff's own certificate reaches payments (401: token asked)
PASS  customer-bff's certificate is CA-signed but not on payment-process's list (403)
PASS  plain HTTP from a peer to the plain port of payments is refused (403)
PASS  plain HTTP from a peer to the plain port of payment-process is refused (403)
PASS  the container's own health check on loopback still works
PASS  no store password in the container logs (matches: 0)
```

The 401 in the third line is the service asking for a token: the handshake succeeded.

## Kubernetes

1. Issue one certificate per service from the bank's PKI or cert-manager, with the service name as SAN and both `serverAuth` and `clientAuth` usage.
2. Create a Secret per service named in `mtls.secretName` with `keystore.p12`, `truststore.p12` and `password` (a file in the mount). Never create it from the dev certificates.
3. Install the baseline once, then the services: `helm install baseline deploy/helm/namespace-baseline`, then for each service `helm dependency build services/payments/deploy/helm` and `helm install payments services/payments/deploy/helm --set image.repository=... --set image.tag=... --set 'mtls.plainAllowedSources={<node CIDR>,<pod CIDR>}'`. The charts ship with this list empty and refuse to render until it is set; on kind add `-f values-kind.yaml` (172.18.0.0/16, 10.244.0.0/16) instead.
4. A monitoring scraper (Prometheus) is not in any `allowedCallers` list, so the policy refuses it. Add its namespace or pod selector to `networkPolicy.extraIngress` of each chart it scrapes, or the metrics endpoint stays dark.
5. The cluster's network plugin must enforce `NetworkPolicy` (Calico, Cilium, and kindnet of recent kind). Without it the policies are accepted and ignored.

The baseline denies all ingress and egress in the namespace, then allows DNS and Keycloak egress, and ingress to Keycloak and to the infrastructure pods it lists (`postgres`, `kafka`, `redis`; delete those that run outside the namespace). Each service chart then allows its callers (ingress) and its destinations (`networkPolicy.egress`). The pod label `app.kubernetes.io/name` is the contract: the edge gateway and the back-office console must carry it. The screening and fraud systems of a bank go in `networkPolicy.extraEgress`.

The library chart is consumed by a `file://` dependency until it is published to the chart registry; then change the `repository` line of each service chart, and keep the pinned version.

Policy refusal on a real cluster: the real `NetworkPolicy` objects of the baseline, `payments`, `customer-bff` and `payment-process` charts were applied to a kind cluster (v0.33, the built-in kindnet enforces policies) with stand-in pods for the services, and `wget` was run between pods. The mTLS port is the one the chart sets; the plain port 8082 is open only to `back-office`:

```
CONNECTED  customer-bff -> payments:8443
CONNECTED  payment-process -> payments:8443
REFUSED    rogue -> payments:8443
REFUSED    customer-bff -> payments:8082
REFUSED    rogue -> payments:8082
CONNECTED  back-office -> payments:8082
REFUSED    back-office -> payments:8443
```

This tested the policies, not the services' TLS (the stand-ins speak plain HTTP). TLS between real pods is tested only in compose.

Check every chart without a cluster:

```
tools/check-helm.sh      # helm dependency build, helm lint and kubeconform -strict for the library, the baseline and every service chart
```

## Dev certificates are refused outside the demo

`tools/gen-dev-mtls-certs.sh` puts `OU=DEV-ONLY` in the subject of the CA and of every service certificate. With `horus.mtls.enabled=true`, the production secret guard in `common-web` opens the key store and the trust store when the environment is prepared, before any bean, and refuses to start when a certificate in either has `OU=DEV-ONLY` (or the older CA name `HORUS dev mTLS CA`) in its subject or issuer, or when a store cannot be opened. It runs unless a `dev`, `demo` or `simulator` profile is active, the same rule as for demo secrets, so the compose demo starts as before. The message names `horus.mtls.key-store` or `horus.mtls.trust-store`, never the path or the subject.

Check a store before you mount it (no output means no dev certificate):

```
keytool -list -v -storetype PKCS12 -keystore truststore.p12 -storepass "$(cat password)" | grep -iE 'DEV-ONLY|HORUS dev mTLS CA'
```

## Not in this change

- Automatic certificate reload (a restart is needed), and a certificate revocation list (a leaked key is handled by replacing the CA, runbook 2.4).
