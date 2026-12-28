# Threat model: digital bank (open items)

This file lists residual risks the product owner must accept or reject. Each entry names the asset, the exploit scenario, the control in place, the verification and the owner of the decision.

## R-01: Customer named in headers on reads and some writes (until #456)

Status: **for Luong's acceptance.** Raised in the security review of #457; decision D-100, [ADR-0011](adr/0011-token-exchange-on-payment-submit.md).

| Item | Detail |
|---|---|
| Asset | Customer data (balances, payment status, payees) and the state-changing calls listed in ADR-0011 under "State-changing calls that still name the customer in headers". |
| Threat | Spoofing. A service token with `svc:on-behalf` (`payments-bff-svc`, `customer-bff-svc`) names the customer in `X-Customer-Id` and `X-Tenant-Id`, and the callee believes it. Whoever holds such a credential, or a compromised BFF, can read or change data of any customer of the tenants the client may act for. A token exchanged for the payment start (valid 60 seconds, audience `payment-process`) also inherits the default scopes of the requesting client: `svc:on-behalf`, `svc:payment.read`, `svc:payment.step-up` and `svc:payment.creditor.read`. Until it expires it works on the reads of `payment-process`, on the **step-up write** (`POST /payments/{id}/step-up`, which takes the customer from the headers) and on the **unmasked creditor read**, not only on reads. |
| Control now | The payment start no longer trusts the headers: it takes the customer from an exchanged, single-use token and refuses a header that disagrees (D-100). Elsewhere: the token audience and `azp` are checked at every callee, `X-Tenant-Id` must be in the client's `allowed_tenants`, the BFF takes the customer only from the verified customer token, no new state-changing call may use the headers (ADR-0011, header rule 2), the edge does not route `/process` or `/api` of the services (`platform/edge-gateway/src/main/resources/application.yml`, `tools/smoke.sh` step 5), and `payment-process` refuses every bearer token on the engine routes `/api/bpm/**` and `/bpm/**` (`HostSecurityConfiguration.sessionOnly`, test `TokenSeparationTest.anExchangedTokenCannotStartOrReadAnEngineProcessDirectly`), so an exchanged token cannot start an engine process and skip the customer-from-claims binding, the single-use mark and the body checks. |
| Residual risk | Reads of every customer by anyone holding a BFF credential; changes to payees, proxy registrations and step-up challenges in the listed calls. Through the exchanged token, inside its 60 seconds and the audience `payment-process`: a step-up challenge answered for any customer named in the headers, and the unmasked creditor of any payment. The `svc:on-behalf` inheritance is not removed here; it goes with #456. Starting a payment this way is closed: `POST /process/v1/payments` takes the customer from the claims and the token once, and the engine routes refuse bearer tokens. |
| Control in place | Every service checks the audience and the client (`azp`) of each token, and refuses to start when `OIDC_AUDIENCE` or `OIDC_ALLOWED_CLIENTS` is blank (#130), so a `svc:on-behalf` token reaches only the services it is meant for. A refused token gets one generic error and the reason goes to the server log only (#132). `svc:on-behalf` is held by the two BFF clients and is for iam only on the step-up path ([ADR-0010](adr/0010-customer-step-up-behind-a-port.md)); callers cannot name a customer without it. The risk stays open until #456. |
| Closes with | #456: every read and the listed calls move to token exchange, `svc:on-behalf` leaves the BFF clients and the header path is deleted. It must be finished **before any bank pilot or any customer demo outside HORUS**. |
| Verification | Today: `TokenSeparationTest` (headers on start refused), `tools/smoke.sh` step 7. At #456: a service token with a forged header reads nothing. |
| Decision | Accept until #456 (product owner), recorded in D-100. |

Step-up on-behalf scope (#398, security review of #410): `svc:on-behalf` and `svc:iam.step-up.consume` are for iam only ([ADR-0010](adr/0010-customer-step-up-behind-a-port.md), "Scope of `svc:on-behalf`"). payments-svc holds them as optional client scopes and asks for them on a token whose audience is iam (a second one, for the customer service, carries the customer scopes); the token it sends to core-acl and payment-hub-acl has neither, so a compromised or logging ACL cannot replay it to iam `/consume` with any `X-Customer-Id`. Both ACLs have an ArchUnit rule that no class calls `requireCustomer()`. A lockout expires the customer's other pending challenges, and iam refuses a shown amount that differs from the signed facts. The iam and customer tokens are not narrower in the other direction: Keycloak adds the client's default scopes to every client-credentials token, so they also carry the `core-acl` and `payment-hub-acl` scopes and audiences, and iam or customer could replay theirs to an ACL (low impact: an ACL never names a customer). Residual risk: the BFFs still hold `svc:on-behalf` until #456.

## R-01a: Payee list shows `proxyValue` unmasked (#400, deferred)

Status: **Proposed — awaiting Luong.** Raised in An's review of #394; the owner of the closing work is the payments BFF (`backend-engineer`).

| Item | Detail |
|---|---|
| Asset | The proxy value (a mobile number or NRIC) of a customer's own saved payees. |
| Threat | Information disclosure. `GET /v1/payments/payees` returns `proxyValue` in clear to the signed-in customer's session. |
| Control now | The list is the customer's own saved payees, scoped by the customer from the verified token; no cross-customer exposure was found (An, review of #506). |
| Residual risk | A shoulder-surfed screen, a screenshot or a client-side log shows the full number of a saved payee. |
| Closes with | Look up a payee by `payeeId` and return a masked value (`proxyValueMasked`) in the list; the clear value is then sent only at creation. Done when a test shows the list carries no clear `proxyValue`. |
| Verification | Today: none for masking. At closure: `PayeeManagementApiTest` asserts the masked field only. |
| Decision | Proposed — awaiting Luong. Not accepted until the product owner records it. |

## R-03: core-acl entries read leaves `customerId` optional (#322, 1.x contract)

Status: **Proposed — awaiting Luong.** Raised in An's review of #514 (M3); the owner of the closing work is `backend-engineer` (Hải), in `adapters/core-acl`.

| Item | Detail |
|---|---|
| Asset | The entries of a core account, including the payer note of a credit. |
| Threat | Information disclosure. `GET /core/v1/accounts/{accountId}/entries` takes `customerId` as an optional parameter. When it is left out, the owner is not checked, so any holder of `svc:core-acl.read` can read the entries of any account of its tenant. |
| Control now | `payments` always sends `customerId` after it has checked the caller owns the account (`RestCoreEntries` refuses an empty one, test `RestCoreEntriesTest`). The core-acl simulator answers 404 `CORE_ACCOUNT_NOT_FOUND`, the same as an unknown account, when `customerId` is given and is not the owner, and 422 when it is given empty (`CoreAclEntriesTest`). The tenant comes from the token. `svc:core-acl.read` is held by service clients only, never by a customer or BFF client. |
| Residual risk | A service holding `svc:core-acl.read` that omits `customerId` reads any account of its tenant. Making the field required is a breaking change of the 1.x contract, so it is not done here. |
| Closes with | `customerId` required on this endpoint in the next major version of the core-acl contract, or a separate scope for reads without an owner. Done when a read without `customerId` is refused in a test. |
| Verification | Today: `CoreAclEntriesTest.anotherCustomersAccountAnswersLikeAnUnknownOne`, `RestCoreEntriesTest`. At closure: a negative test for the read without `customerId`. |
| Decision | Proposed — awaiting Luong. Not accepted until the product owner records it. |

## R-02: No ongoing screening of existing customers (until ADR-0012 is built)

Status: **open, M2 exit gate.** Raised in the review of #495; design in [ADR-0012](adr/0012-ongoing-customer-rescreening.md), revised after the security review of #496.

| Item | Detail |
|---|---|
| Asset | The sanctions and watch-list control on customers. D-110 exempts an own-account transfer from name screening because the customer is "under ongoing monitoring". |
| Threat | A customer clean at onboarding later appears on a list. Nothing sets `restricted` or `SUSPENDED` on the customer (no writer exists outside seed data), and per-payment screening has no link to the customer record, so the customer keeps paying and own-account transfers skip screening. |
| Control now | Per-payment counterparty screening for third-party payments only. |
| Control when built | Re-screening on list-version change, on a schedule and on a name change; a case; per-control holds (the effective restriction is the union of open holds, so a LIFT frees only its own hold); a maker-checker restrict API with bound proposals and locked approval; an interim hold on a true hit (on in both profiles, a floor for bank profiles, with a 1 working day alarm); operator sign-in by PKCE with `azp` and role checks, deny by default, tenant from the token; a minimal eligibility event with no reason or case ids on an ACL-restricted topic; fail closed on a missing or unknown result, a list-version watermark, and alarms on run age, unscreened list age, poll failure and case age (2 working days); `DISMISS` and `LIFT` on `SINGLE` in the demo and `SPLIT` as the bank default and floor; append-only audit enforced in the database by trigger and grants. Later slice: hash chain and export, audit topic, settings maker-checker API, manual run, name-change trigger, MFA enforcement. |
| Residual risk (to accept in writing) | (1) Window before approval: the interim hold is on, so a `TRUE_HIT` is held after one poll plus one run (about 15 plus 21 minutes at the ADR assumptions); a `POSSIBLE_HIT` places no hold and waits for the 2 working day case alarm. (2) The recall cut-off is the hold's commit time. Orders not yet released to the rail are cancelled through the hub by hand in M2; orders at `ACCP` or later are not reversed and compliance reviews them; proactive cancel by event is later. (3) Standing and future-dated orders must pass the RECHECK in M2; a scheduled path that does not is a blocking finding, not an accepted risk. (4) The RECHECK and the hub hand-off are not atomic: about 1 s at p99 [ASSUMPTION, to measure in the M2 test]. (5) Outgoing payments are covered; inbound credits are accepted and held with no auto-reject, no return and no notice to the customer or the sender, documented, and enforced only when the bank's core lien exists; cards, loans and other channels are out of scope with Bảo as owner. (6) In the demo profile one role (`SINGLE`) lets any `compliance-operator` approve another's proposal; the bank profile defaults to `SPLIT` and `SPLIT` is its floor, and Luong accepts this residual risk in writing for bank profiles. (7) A name-only match gives false positives and a false lock-out is possible until dismissed. |
| Closes with | ADR-0012 built, the negative tests for operator authentication, tenancy, fail-closed and the event deny-list passing, and the residual windows above accepted in writing. R-02 is not closed before those tests pass. |
| Verification | Named tests in `customer`, `payments` and `tools/smoke.sh` (ADR-0012 decisions 4 to 12), reviewed by An at the M2 exit gate. |
| Decision | Security review approved (An) and domain answers recorded (Bảo). Product owner to accept ADR-0012, the M2 exit gate on this build, and residual risk (6) in writing for bank profiles; no M2 exit before it is built. |

## Residual risk: read ceilings on account facts and balances (#390)

Proxy and QR lookups, and own-bank name checks, are capped per party and now per tenant together (`PAYMENTS_PROXY_LOOKUP_TENANT_MAX`). The account-facts read and the `balances:query` call have no ceiling and no read audit yet: a stolen BFF or service token can read them at the speed of the network, but only for customers of its own tenant (the tenant comes from the token). Proposed for acceptance until the M2 gate; the follow-up is a per-client ceiling keyed on client and tenant, and a read audit row that holds no account id and no balance.

| Item | Detail |
|---|---|
| Owner | `backend-engineer` (Hải), in `services/payments`. |
| Closing issue | #390 follow-up: per-client ceiling and read audit for `GET /api/v1/accounts/{accountId}/facts` and `POST /api/v1/accounts/balances:query`. |
| Decision | Proposed — awaiting Luong. Not accepted until the product owner records it. |

## R-04: Masked confirmation of an overseas beneficiary (#338, ADR-0014)

| | |
|---|---|
| Asset | The beneficiary of a payment abroad, and the customer's money. |
| Exploit scenario | Malware or a malicious overlay on the customer's device places an overseas order with a mule beneficiary. The masked view (first letter of each name word, last four characters of the account, bank, country, credit amount) is built from what was typed, so it looks right, and the customer confirms it with step-up. |
| Control in place | The step-up is bound to a keyed digest of the full creditor, the payment id, the tenant and the type, so nothing can be swapped after the confirmation (ADR-0014). The bank and the credit amount are shown with the masked name and account. Screening by name, bank and country, the name check, the corridor cap, the cooling-off after a new device and the scam scoring run before the order is reserved. |
| Residual risk (to accept in writing) | The step-up proves the customer confirmed what the app showed, not that the beneficiary is the one they meant. A fraudster who controls the entry on the device is not stopped by the binding. |
| Closes with | Not closed. Reduced by screening and the scam controls. |
| Decision | Luong to accept in writing before the M6 demo (An's review of #338). |

## R-05: Keeping time and encryption of the registered payee name (#548, #718, V50)

| | |
|---|---|
| Asset | The full name of a payee. It is personal data. It is stored in `payments`: `pay_proxy_lookup.payee_name_registered` (V50), `pay_own_bank_name_check.name_registered` (V61, one row per customer and account of this bank) and `pay_order.creditor`; and in `payment-process`: `prc_payment_case.creditor_name` and the process variable `creditorName`. A payment abroad keeps the name sealed with the rest of its beneficiary. |
| Why it is kept | Two uses need the full name; the customer only ever sees the masked one. Screening reads it through the service route. `payments` itself compares it with a fresh answer of the hub before it sends a payment that was let go after it was held (#701, D-156). |
| Exploit scenario | A database dump, a backup, a read replica, an export or a log line shows the full names of payees that customers looked up. |
| Control in place | `payments` gives the name to other services on two routes: `GET /api/v1/proxy-lookups/{lookupId}/registered-name`, which answers 404 for another tenant's lookup, and `GET /api/v1/accounts/{accountId}/registered-name` (#744), which answers for the customer the service acts for. Both need a service scope (`svc:payments.read` or `svc:payments.write`) and take the tenant from the token. `payment-process` stores the name with the payment, sends it to screening and puts it in the order. The response is `Cache-Control: no-store`. Every read is audited in the append-only table `pay_registered_name_read_audit` (tenant, lookup id or account, calling service, found or not, time, and for an account the customer and the kind of known payee; never the name), including a probe for an unknown lookup. The record types that carry the name (`ProxyLookup`, `ProxyFound`, `Resolution`, `RegisteredNameDto`, the hub reply `ProxyReply`, the ACL `ProxyLookupDto`, the screening gateway records) override `toString()` so the name is not printed. The customer responses carry the masked name only, and tests assert it. |
| Retention rule (decided) | The name is kept while a payment can still need it: until the order that uses the lookup is final, plus 24 hours; for a lookup no order uses, until its end plus 24 hours. It is never erased while an order is open. Then the column is set to null; the masked name and the other lookup fields stay. A lookup with a null name fails closed in screening (`NAME_UNAVAILABLE`) and cannot be renewed, so a purged lookup sends no payment. |
| Encryption plan (decided) | Encrypt the column with AES-256-GCM, the way the bill reference is protected (`AesGcmBillReferenceProtector`): key from the environment or the key service, never from config files, key id stored with the value so the key can rotate, tenant id and lookup id as associated data. The name is never an index or a search key. Backups and exports are treated as personal data. |
| Residual risk | Open until #718 is done. Until then use demo data only; access is limited by the database access controls and the encrypted-at-rest volume of the platform. |
| Closes with | To be in place before real customer data (#718): a scheduled job that sets `payee_name_registered` to null per the rule above (tested with a fixed clock), and a forward-only migration or write path that stores the name encrypted, for every place listed under Asset. |
| Decision | Proposed. The retention rule and the encryption plan are the engineering recommendation; Luong to accept before 1.x. |

## R-06: Demo Keycloak realm and admin password (#130, #132)

Status: **Proposed.** Raised in the security review of #130 and #132. Not accepted; the product owner accepts or rejects it in writing.

| | |
|---|---|
| Asset | Every token the bank's Keycloak issues: the service clients (`services`, the BFF and ACL clients), the customer and operator sign-ins, and the realm itself. |
| Exploit scenario | `deploy/keycloak/horus-bank-realm.json` falls back to the demo client secrets (`${SERVICES_CLIENT_SECRET:horus-services-demo}` and the like) and carries demo users with demo passwords (`Satish-demo-1`, `Maker-demo-1`, `Checker-demo-1` and others). Compose imports it with `--import-realm` and sets the Keycloak admin password to `admin-demo` unless `KEYCLOAK_ADMIN_PASSWORD` is set. The repository is public. Anyone who reaches a Keycloak started from that file without overrides can mint tokens as the `services` client, sign in as a demo customer or operator, or take over the realm as admin. |
| Control in place | Each service refuses to start with a demo or empty secret outside a `dev`, `demo` or `simulator` profile (`ProductionSecretGuard`, before any bean is created). That covers only the service's own copy of a secret. Keycloak is outside it: a Keycloak with the demo secrets still accepts them while every service holds a real one. |
| Deploy-time control (required) | The production Helm chart and the production runbook must not import `horus-bank-realm.json` and must not start Keycloak in `start-dev` mode. The bank's realm is created from its own export with no demo users and with client secrets from the secret store. The Keycloak admin password comes from a secret (`KC_BOOTSTRAP_ADMIN_PASSWORD` from a Kubernetes secret), never from a default. The release checklist of the chart carries both checks. |
| Owner | DevOps lead, owner of `deploy/` and the production chart. |
| Verification | At the chart: a check that fails when the chart mounts or imports `horus-bank-realm.json` or when the admin password is a literal value. Today: no production chart exists; compose is for a laptop demo only (README, "demo credentials"). |
| Residual risk (to accept in writing) | Until the chart and its check exist, nothing stops an operator from starting Keycloak from the demo realm in a shared environment. |
| Closes with | The production chart with the check above. Must be in place before any bank pilot. |
| Decision | Luong to accept or reject in writing. |

## R-07: Service to service traffic, mTLS and network policy (#129, #48 item 4)

| | |
|---|---|
| Asset | The money services (`payments`, `payment-process`, `ledger`) and the calls between them. |
| Exploit scenario | A pod that is not a caller (a compromised container, a rogue workload in the cluster) connects to a money service directly and replays or forges service calls, listens to the traffic, or uses a key stolen from another service. |
| Control in place | The money services open an HTTPS port that needs a client certificate signed by the bank's CA. A filter then checks the certificate's name against that service's list of allowed callers; an empty list refuses everyone. The name is a DNS SAN, or the CN only when there is no SAN, read from the parsed RFC 2253 subject so an escaped comma cannot add a CN (tests run the servlet filter itself: no certificate, allowed peer, CA-signed peer not on the list, empty list, SAN that differs from the CN, CN-only certificate, escaped-comma CN). The plain port lets in only loopback and the listed networks (`plain-allowed-sources`; empty means loopback only) and refuses the rest with 403, in compose and in Kubernetes, where the network policy also limits it. In Kubernetes a namespace baseline denies all ingress and egress, and every service chart allows only its callers and destinations. The store password is a mounted file, not in an environment variable, JVM option or log (proved with the container logs). The caller still presents a service token, so the certificate adds to the token. Procedure, proof and rotation: [mTLS and network policy](how-to/mtls-and-network-policy.md), [runbook](runbooks/rotate-service-secrets-and-certificates.md). |
| Residual risk (to accept in writing) | (1) The plain port of each service stays open to its operator path (the back-office console, the laptop's published ports in the demo, probes): it carries user and operator traffic. In Kubernetes the application lets in the CIDRs of `mtls.plainAllowedSources` (the node network for the probes, and the pod network where `back-office` runs); pods in those CIDRs are held back only by the network policy, so the cluster's network plugin must enforce policies (a precondition in the how-to). (2) There is no revocation list: a leaked service key is revoked by replacing the CA (runbook 2.4). (3) The dev certificates of `tools/gen-dev-mtls-certs.sh` carry `OU=DEV-ONLY`, and a service outside a `dev`, `demo` or `simulator` profile refuses to start when its key or trust store holds one (production secret guard, #575). A bank CA whose subject mimics the marker is refused too; a dev certificate re-signed without the marker is not detected. (4) A restart is needed to load a new certificate. (5) The network policies were applied to a kind cluster (#570) with stand-in pods that speak plain HTTP, not the real service images: the run proves the policies, not TLS between real pods, which is proved in compose only. (6) The allowed-callers name list and the pod labels of the network policy are two lists that must agree; the chart derives both from `networkPolicy.allowedCallers`. |
| Closes with | A cluster run of the policies in CI. The dev-certificate guard is in place (#575). |
| Decision | Luong to accept the residual risk in writing before a bank pilot. |

## R-08: What a renewed name check compares (#701, D-156)

Status: **for Luong's acceptance.** To be settled before real customer data.

| | |
|---|---|
| Asset | The payee the customer confirmed, for a PayNow payment that was let go after it was held. |
| What is compared | The hub's fresh answer must give the same full registered name (only case and repeated spaces may differ), the same bank and the same masked name. The payment is then sent to exactly the lookup that was compared, and hub contract 1.5.0 fixes the account behind it. Any other answer sends nothing. |
| Control in place | `NameCheckRenewal` runs only for a payment that the tables of `payments` show as let go. One renewal per payment, at most three questions, an append-only record without names (`pay_name_check_renewal`), a counter and an alert rule. |
| Residual risk (to accept in writing) | The hub gives no stable identifier of the account, so two accounts with the same full name at the same bank compare as equal. |
| Before real customer data | Ask the bank's hub for a stable account token and compare it too, and confirm with that hub that a `lookupId` pays the account it was resolved to. |
| Verification | `NameCheckRenewalTest`, `NameCheckRenewalApiTest`, `SharedBalanceTest.aLookupPaysTheAccountItWasResolvedToAlsoAfterTheNumberMoved`. |
| Decision | Product owner to accept in writing. |
