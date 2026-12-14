# M1 acceptance record: Transfers, Pay Anyone in Singapore (#298)

Final run on 14 Dec 2026 (UTC) by Tín (QA) against `main` at `48366b3` (#455 token exchange on submit, PR #468, merged) plus this branch. Real stack: `docker compose down -v`, `make demo` (every image rebuilt, volumes dropped, Keycloak recreated from the realm with `rohan`), every customer call through the edge on `localhost:8080` with the session cookie of the user named. The hub refusals in rows 10 and 10a start the payment on `payment-process` with an exchanged token and script the simulated hub with the `acl-demo` client, as `tools/demo-m0.sh` does.

**Result: 26 of 26 checks pass (22 from the M1 record, 4 new for #455), 0 fail, 0 defects open.** Three gaps are stated below and are not covered by this result.

## Final run, 14 Dec

| # | Criterion | Result | Evidence |
|---|---|---|---|
| 1 | Stack healthy, smoke | Pass | `make demo` ended `SMOKE PASSED` (exit 0). `tools/demo-m0.sh`: `OK: 1 settled pmt_01M9TECTGRCDTDT3VC3C5M4X49 COMPLETED, hub ACSC`; `OK: 2 rejected ... REJECTED CREDITOR_ACCOUNT_CLOSED (AC04)`; `OK: 3 lost ... COMPLETED by a status query after 26 s`; `OK: 4 pending ... COMPLETED after PDNG then ACCP` |
| 2 | `GET /v1/payments/fast-participants` | Pass | `200`, 8 banks (`CITISGSG` to `UOVBSGSG`) |
| 3 | Pay anyone, other bank (S$120.00, DBS 0123456789) | Pass | `pmt_01M9TEYRSF5B6T20M93EGV950F` `COMPLETED`, `SG_FAST_ACCOUNT`, `amountMinor 12000` |
| 4 | Own-bank name check is masked | Pass | `GET /v1/payments/own-bank-accounts/100-300001-5/holder-name`: `200`, `Cache-Control: no-store`, `{"holderName":"Rohan N***"}` |
| 5 | Pay anyone, own-bank account (#450) | Pass | `pmt_01M9TEZAKXXKPEKMP559HWEJC4` to `100-300001-5` / `HORUSSGSG`: `COMPLETED`, `SG_FAST_ACCOUNT` |
| 6 | Idempotent replay | Pass | same `Idempotency-Key` and body: `pmt_01M9TEYRSF5B6T20M93EGV950F` both times, no second payment |
| 7 | Saved payees: add, replay, rename, delete, list | Pass | add `201 newPayee=true` (`pye_01M9TF10MD07FJG4FRFQHHHCC4`); replay same key and token `201`, same `payeeId`; rename `200`; delete `200`; the list no longer shows it |
| 7b | Contract test, fresh stubs | Pass | `mvn -q install -DskipTests` in `process/payment-process`, then `mvn -Dtest=PaymentProcessContractTest verify` in `experience/payments-bff`: `Tests run: 11, Failures: 0, Errors: 0`, `BUILD SUCCESS` |
| 8 | First payment to a new payee needs step-up, the next does not (#453) | Pass | `pmt_01M9TFJ1KTGJ12NRH6MP0B6RJ8` S$30: `PENDING_AUTH`, sign `202`, `COMPLETED`; `newPayee` then `false`; next S$30 `pmt_01M9TFM2GQ5AR87BGP8E19K9Y3` `COMPLETED` with no step-up |
| 9 | Payee changes write an audit event | Pass | `customer.cus_payee_audit` for `pye_01M9TF10MD07FJG4FRFQHHHCC4`: `ADDED`, `RENAMED` ("from 8 to 10 characters", no name stored), `DELETED`, all `PASSKEY`, actor `C-1001`, `sup_` reference. For `pye_01M9TFG4Z8PV6NNWX86VSNWCPW`: `ADDED`, `FIRST_PAYMENT_RECORDED`. Outbox: `customer.payee.added.v1`, `renamed.v1`, `deleted.v1` once each |
| 10 | Name check, hub refusal BE01 shows `NAME_MISMATCH` (#451) | Pass | `pmt_01M9TEZRPSAZ0APMXJ7NRBH1NN`: `REJECTED NAME_MISMATCH`, "The name does not match the account. No money moved. Check the name and try again." |
| 10a | Sensitive or unlisted hub refusal reaches the client generically | Pass | `FRAD` `pmt_01M9TEZZ0SC77MYE2CFV6FE0EY`, `RR04` `pmt_01M9TF059ZJ6HDRJMM02DAZQ6D`, unlisted `MS03` `pmt_01M9TF0BJMJGXB5SCWY1BXR4Z5`: each `REJECTED PAYMENT_DECLINED`, "The payment could not be completed. No money moved. Please contact us if you need help." No hub code in the answer |
| 10b | Over-limit wording | Pass | S$5,000 `pmt_01M9TEZQJ8PVV4S3G42HWSMXKD`: `REJECTED LIMIT_EXCEEDED`, "This payment is over your limit. No money moved. Lower the amount or change your limit in Settings." |
| 10c | A second customer using a saved payee id still needs step-up | Pass | rohan pays S$30 with satish's `payeeId` after satish's first payment cleared `newPayee`: `pmt_01M9TFM5MP4JRFB50AT9EYCE76` is `PENDING_AUTH`; his read of the payee is `404 PAYEE_NOT_FOUND` |
| 11 | S$1,000 step-up | Pass | `tools/demo-step-up.sh`: `OK: 1 confirmed pmt_01M9TEJHPS5P300DC3V100TJ2Y S$1,000.00 signed with Face ID and sent, COMPLETED`; `OK: 2 expired pmt_01M9TEJQA6XW6WC7GNP3PVCYWW not confirmed in time, REJECTED STEP_UP_EXPIRED, nothing sent` |
| 12 | PayNow proxy pay (+6591112222, S$25.00) | Pass | `tools/demo-pay-proxy-qr.sh`: `OK: 1 proxy pmt_01M9TEG39N1CX2MBG44VE8J1G7 S$25.00 to the PayNow mobile number, COMPLETED` |
| 13 | PayNow registration: link, link again (#452) | Pass | step-up `PROXY_REGISTER`, `POST /v1/payments/proxy-registrations` `201`, `maskedProxy ****4567`, `maskedName S***** K****`, `ppr_01M9TFN15SEZGT3GB2X4RAW3PK`; again `409 PROXY_ALREADY_REGISTERED` |
| 14 | PayNow registration: remove | Pass | `DELETE` `204`, list `{"registrations":[]}` |
| 15 | QR: fixed amount, mismatch refusal, SGQR label | Pass | `OK: 2 QR pmt_01M9TEG6FHDYFWZ6B210MTZCDJ ... COMPLETED, status shows SGQR`; `OK: 3 QR amount mismatch pmt_01M9TEG9P4SFT2ANHXDTG0D3DX REJECTED QR_AMOUNT_MISMATCH, nothing sent` |
| 16 | Cross-customer | Pass | rohan reads satish's `pmt_01M9TF5SDNDRPGYH6322PFKX77`: `404`, same as an unknown id; step-up challenge on it `404 PAYMENT_NOT_FOUND`; satish's payee `404 PAYEE_NOT_FOUND`; rohan's list shows only his own payees; confirms satish's `pxl_01M9TFNYQ8G81HYDXAWCG5BCSZ` `404 PROXY_LOOKUP_NOT_FOUND`; pays with it `REJECTED PROXY_LOOKUP_MISMATCH` |
| 17 | customer-web against the real BFF | Pass | Playwright (chromium, 1440x900) signed in as satish at `http://localhost:8080`. PayNow ID `+65 9111 2222`: name `T** W** M***`, `POST /v1/payments` `202`, final screen "Sent S$25.00" (`pay_order` `SETTLED`, `SG_P2P`). QR (Kopi Corner payload of `tools/demo-pay-proxy-qr.sh`): name `KOPI CORNER PTE LTD`, `202`, final screen "Sent S$12.50" (`SETTLED`). Neither asked for step-up (under the threshold) |
| 18 | #455 payment submit uses the exchanged token | Pass | every payment started at the edge above (rows 3, 5, 8, 12, 15, 17) completed, and the BFF's own service token (`payments-bff-svc`, with or without `svc:payment.start`, with `X-Customer-Id: C-1001`) is refused on `POST /process/v1/payments`: `403 TOKEN_NOT_ALLOWED` and `403 FORBIDDEN`. So the BFF can start a payment only through exchange. Decoded exchanged token: `aud payment-process`, `azp payments-bff-svc`, `customer_id C-1001`, `tenant_id bank-a`, `exp - iat 60` |
| 19 | #455 a header mismatch is refused | Pass | exchanged token for satish with `X-Customer-Id: C-1002`: `403 CALLER_MISMATCH`. The same token form with `X-Customer-Id: C-1001`: `202` |
| 20 | #455 jti replay is refused | Pass | an exchanged token used once for `pmt_01M9TFPPB6374QX5X4A8TBC6S6` (`202`), presented again: `401 TOKEN_INVALID`. `tools/smoke.sh` step 7 also passed in `make demo` |
| 21 | #455 the exchanged token gets 403 on the engine routes | Pass | `POST /api/bpm/processes/v1/instances` `403`, `GET /api/bpm/processes/v1/instances` `403`, `POST /bpm/processes/v1/instances` `403`. `TokenSeparationTest`: `Tests run: 13, Failures: 0, Errors: 0` |

Counting: rows 1 to 17 (with 7b, 10a, 10b, 10c) are the 22 checks of the earlier record, row 13 counting as two (link, link again). Rows 18 to 21 are the four #455 criteria. Total 26, all pass.

Screenshots (1440x900, taken about nine seconds after the payment was sent, refreshed in this run):
- `docs/acceptance/m1-screens/paynow-id-sent-1440x900.png`
- `docs/acceptance/m1-screens/qr-sent-1440x900.png`

## Known gaps

These are not covered by the pass count. They are stated so that the acceptance is informed.

1. **Cross-tenant isolation was not exercised.** The stack seeds one tenant (`bank-a`). Customer-to-customer isolation inside the tenant is tested (rows 10c, 16); a second tenant's data never being visible to the first is not. It needs a second seeded tenant and belongs to the first multi-tenant profile.
2. **Elapsed-day behaviour was not tested.** Business-date rollover, daily limit reset at `resetsAt`, and anything that depends on the clock moving past a day were not run. The step-up expiry was run (row 11), a day change was not.
3. **#456 header reads remain.** Reads and the listed state-changing calls still name the customer in `X-Customer-Id` and `X-Tenant-Id` with `svc:on-behalf` (ADR-0011). Only the payment start was moved to token exchange. See THREAT-MODEL R-01 below.
4. Elapsed days for M1 (the red-team kill criterion) is not recorded here; it belongs to Tiến and Mai.

## For Luong's acceptance: THREAT-MODEL R-01

Customer named in headers on reads and some writes (until #456). Status in `docs/THREAT-MODEL.md`: for Luong's acceptance, decision D-100.

- Closed in this milestone: the payment start takes the customer from an exchanged, single-use token (60 seconds, audience `payment-process`) and refuses a header that disagrees (rows 18 to 21).
- Still open: a holder of a BFF service credential (`svc:on-behalf`) can read, or change through the listed calls, data of any customer of the tenants the client may act for. An exchanged token also inherits `svc:on-behalf`, `svc:payment.read`, `svc:payment.step-up` and `svc:payment.creditor.read` for its 60 seconds (visible in the decoded scope above), so it works on those reads and on the step-up write.
- Closes with #456. It must be finished before any bank pilot and any customer demo outside HORUS.
- The decision for Luong: accept R-01 until #456, as recorded in D-100, or require #456 before M1 is accepted.

## Notes
- The edge allows 5 sign-ins, payments and step-up submissions a minute (`429 RATE_LIMITED`), and iam 10 new step-up challenges per customer in 15 minutes. One sign-in and one payee-sign call answered `429` during this run when probes went too fast; they were repeated after the window. By design, not defects.
- A first attempt at row 8 ended `REJECTED` because the step-up sign was throttled and the payment waited past the five-minute window. The repeat with the sign inside the window passed (row 8 above).
- `tools/demo-step-up.sh` step 2 waited 330 s on the default five-minute window and passed.
- One probe in row 19 reused an `endToEndId`, so its second payment ended `FAILED DUPLICATE_PAYMENT`. That is a property of the probe, which is why the end-to-end id is checked.
- The customer-web Playwright suite (`make e2e`) runs against a stand-in edge by default; the real-stack run in row 17 was a purpose-written script against `localhost:8080`, not that suite.

## History

### Run of 11 Dec (superseded)

Against `main` at `c99ebd0`: 9 pass, 4 fail (#450 to #453), 1 pending a decision, 2 not verified or not run. Defects #450 (own-bank account number rejected), #451 (`NAME_MISMATCH` shown as BE01), #452 (payments container without `CUSTOMER_URL`), #453 (first payment to a saved payee rejected) were fixed in #458 to #462 and re-verified on 12 Dec and again above.

### Run of 12 Dec (superseded)

Against `main` at `4ae1e9a`: 22 of 22 pass, same checks as above. Superseded by this run, which adds the #455 criteria and runs on `main` at `48366b3`.
