# Threat model: digital bank (open items)

This file lists residual risks the product owner must accept or reject. Each entry names the asset, the exploit scenario, the control in place, the verification and the owner of the decision.

## R-01: Customer named in headers on reads and some writes (until #456)

Status: **for Luong's acceptance.** Raised in the security review of #457; decision D-100, [ADR-0011](adr/0011-token-exchange-on-payment-submit.md).

| Item | Detail |
|---|---|
| Asset | Customer data (balances, payment status, payees) and the state-changing calls listed in ADR-0011 under "State-changing calls that still name the customer in headers". |
| Threat | Spoofing. A service token with `svc:on-behalf` (`payments-bff-svc`, `customer-bff-svc`) names the customer in `X-Customer-Id` and `X-Tenant-Id`, and the callee believes it. Whoever holds such a credential, or a compromised BFF, can read or change data of any customer of the tenants the client may act for. A token exchanged for the payment start (valid 60 seconds) also holds `svc:on-behalf` (Keycloak adds the default scopes of the requesting client) and works on the read calls of `payment-process` until it expires. |
| Control now | The payment start no longer trusts the headers: it takes the customer from an exchanged, single-use token and refuses a header that disagrees (D-100). Elsewhere: the token audience and `azp` are checked at every callee, `X-Tenant-Id` must be in the client's `allowed_tenants`, the BFF takes the customer only from the verified customer token, no new state-changing call may use the headers (ADR-0011, header rule 2), and the edge does not route `/process` or `/api` of the services. |
| Residual risk | Reads of every customer by anyone holding a BFF credential; changes to payees, proxy registrations and step-up challenges in the listed calls. No payment can be started this way. |
| Closes with | #456: every read and the listed calls move to token exchange, `svc:on-behalf` leaves the BFF clients and the header path is deleted. It must be finished **before any bank pilot or any customer demo outside HORUS**. |
| Verification | Today: `TokenSeparationTest` (headers on start refused), `tools/smoke.sh` step 7. At #456: a service token with a forged header reads nothing. |
| Decision | Accept until #456 (product owner), recorded in D-100. |
