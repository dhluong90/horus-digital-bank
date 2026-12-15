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
| Closes with | #456: every read and the listed calls move to token exchange, `svc:on-behalf` leaves the BFF clients and the header path is deleted. It must be finished **before any bank pilot or any customer demo outside HORUS**. |
| Verification | Today: `TokenSeparationTest` (headers on start refused), `tools/smoke.sh` step 7. At #456: a service token with a forged header reads nothing. |
| Decision | Accept until #456 (product owner), recorded in D-100. |

## R-02: No ongoing screening of existing customers (until ADR-0012 is built)

Status: **open, M2 exit gate.** Raised in the review of #495; design in [ADR-0012](adr/0012-ongoing-customer-rescreening.md).

| Item | Detail |
|---|---|
| Asset | The sanctions and watch-list control on customers. D-110 exempts an own-account transfer from name screening because the customer is "under ongoing monitoring". |
| Threat | A customer clean at onboarding later appears on a list. Nothing sets `restricted` or `SUSPENDED` on the customer (no writer exists outside seed data), and per-payment screening has no link to the customer record, so the customer keeps paying and own-account transfers skip screening. |
| Control now | Per-payment counterparty screening for third-party payments only. |
| Residual risk | Customers who become listed after onboarding are never stopped. |
| Closes with | ADR-0012: re-screening on list-version change and on a schedule, a case, a maker-checker restrict API, `customer.restricted.v1`, and the refusal in `payments` and `payment-process`. |
| Decision | Product owner to accept ADR-0012; no M2 exit before it is built. |
