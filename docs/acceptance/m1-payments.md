# M1 acceptance record: Transfers, Pay Anyone in Singapore (#298)

Run on 11 Dec 2026 (UTC) by Tín (QA) against `main` at `c99ebd0`. Real stack: `make demo` (all images rebuilt from this commit, volumes dropped, Keycloak recreated with the #446 realm), every call through the edge on `localhost:8080` with the customer session cookie. No stand-in. For the cross-customer checks a second Keycloak user, `rohan` (C-1002), was created by hand through the admin API (the demo realm holds only `satish`).

Result of the 11 Dec run: 9 pass, 4 fail (defects open), 1 pending a decision, 2 not verified or not run. The re-run of 12 Dec at the end of this file supersedes it: no failures, no open defects.

| # | Criterion | Result | Evidence |
|---|---|---|---|
| 1 | Stack healthy, smoke | Pass | `make demo`: `SMOKE PASSED`; `tools/demo-m0.sh` 4 of 4 OK (settled, rejected AC04, lost status, pending PDNG) |
| 2 | `GET /v1/payments/fast-participants` returns 200 (was 503 on the stale stack) | Pass | `200`, rows `CITISGSG`, ... |
| 3 | Pay anyone, other bank (FAST account, S$120.00 to DBS 0123456789) | Pass | `pmt_01M9KJAG5PV518GY3TRJT254ZV` COMPLETED, type `SG_FAST_ACCOUNT` |
| 4 | Pay anyone, own-bank account: name shown | Pending masking fix | `GET .../own-bank-accounts/100-300001-5/holder-name` returns the full name `Rohan Nair`. Product owner decided today (#370) it must be masked; fix is in a separate PR. Not a pass, no defect opened |
| 5 | Pay anyone, own-bank account: the payment | Fail (#450) | `POST /v1/payments` creditor `100-300001-5` / `HORUSSGSG` returns `422 VALIDATION_FAILED: accountNumber may contain letters and digits only` |
| 6 | Idempotent replay | Pass | same `Idempotency-Key` and body returned the same `paymentId`, no second payment |
| 7 | Saved payees: add (step-up), replay, rename, delete, list | Pass | add `201 newPayee=true`, replay same payee id, rename `200`, delete `200`, gone from list |
| 8 | Saved payees: first payment needs step-up, later ones do not, keyed by payee | Fail (#453, #452) | payment with `payeeId` of a new payee: `REJECTED CONTROL_OUTCOME_MISSING` (`pmt_01M9KK4GYAEBMK379F4TC04V2Y`, `pmt_01M9KKM6R0V8CTCPMTN6V83SRS`), never `PENDING_AUTH`. Without `payeeId` an S$30 payment completes with no step-up. `newPayee` stays `true` after payments |
| 9 | Payee changes write an audit event | Not verified | `payments.pay_control_audit` is empty (it holds control events only); the payee audit lives in `customer`, not inspected in this run |
| 10 | Name check, hub refusal BE01: customer sees `NAME_MISMATCH` and its wording | Fail (#451) | `pmt_01M9KM5YX9F4RP7NSV81GZMZP8` read at the edge: `REJECTED`, `reasonCode BE01`, "The receiving bank or the payment hub refused the payment." Expected `NAME_MISMATCH` and "The name does not match the account. No money moved. Check the name and try again." |
| 11 | S$1,000 step-up demo | Pass | `pmt_01M9KM41RAZ0N4GCTADNRGCPN8`: reads `PENDING, PENDING_AUTH x7` over 16 s (no `PENDING` after `PENDING_AUTH`, no cancel); step-up verified with the demo code, sign `202`, then `COMPLETED` |
| 12 | PayNow proxy pay (+6591112222, S$25.00, name check first) | Pass | `tools/demo-pay-proxy-qr.sh`: `OK: 1 proxy pmt_01M9KJ6B3VFZVRGWZ86Q274P3J ... COMPLETED`; order type `SG_P2P` |
| 13 | PayNow registration: link | Fail (#452) | as shipped `POST /v1/payments/proxy-registrations` returns `503 SERVICE_UNAVAILABLE`; payments log "customer service unavailable (customer ownership check failed)". Diagnostic only: with `CUSTOMER_URL` added by a compose override it returns `201`, another customer's lookup shows `S***** K****`, a repeat gives `409 PROXY_ALREADY_REGISTERED` |
| 14 | PayNow registration: remove | Fail (#452) | no registration can exist as shipped. With the override: `DELETE` returns `204`, the list is empty |
| 15 | QR demo: fixed-amount SGQR, amount-mismatch refusal, SGQR label | Pass | `OK: 2 QR pmt_01M9KJ6E9WK459KGGPHXZDXHY7 ... COMPLETED, status shows SGQR`; `OK: 3 QR amount mismatch pmt_01M9KJ6HFEZZ7EED9ZHG7YGPKP REJECTED QR_AMOUNT_MISMATCH, nothing sent` |
| 16 | Cross-customer: foreign payment id, lookupId, payee | Pass | Rohan reads Satish's `pmt_01M9KJ6B3VFZVRGWZ86Q274P3J`: 404, same as an unknown id; confirms Satish's `pxl_...`: `404 PROXY_LOOKUP_NOT_FOUND`; pays with it: `REJECTED PROXY_LOOKUP_MISMATCH`; reads or deletes Satish's payee: `404 PAYEE_NOT_FOUND`; step-up on Satish's payment: 404 |
| 17 | customer-web against the real BFF (one PayNow, one QR payment) | Not run | the app's Playwright suite runs against `e2e/mock-edge.mjs`; no real-stack browser run was made within this run's budget |
| 18 | Elapsed days for M1 (red-team kill criterion) | Not recorded here | belongs to Tiến and Mai |

## Notes
- `tools/demo-step-up.sh` step 2 (expiry) needs the stack started with `STEP_UP_TIMEOUT=PT20S`; on the default 5 minutes it reports `PENDING_AUTH` after its wait. That is the documented usage, not a defect. The payment later ended `EXPIRED`.
- The edge limits sign-in, payment creation and step-up submissions (5 a minute); the probes were paced to stay under them. The customer's daily limit is S$3,000, which test volume exhausted once (`LIMIT_EXCEEDED`); the stack was reset before the step-up run in row 11.

## Open defects
| Issue | Defect |
|---|---|
| #450 | Payments: Own-Bank Account Number Rejected on Pay |
| #451 | Payments: NAME_MISMATCH Shown as BE01 to the Customer |
| #452 | Deploy: Payments Container Has No CUSTOMER_URL |
| #453 | Payees: First Payment to a Saved Payee Is Rejected |

## Re-run 12 Dec

Run on 12 Dec 2026 (UTC) by Tín (QA) against `main` at `4ae1e9a` (fixes #458 to #462 merged) plus this branch. Real stack: `docker compose down -v`, `make demo` (every image rebuilt, volumes dropped, Keycloak recreated from the realm with `rohan`), all calls through the edge on `localhost:8080` with the session cookie of the user named. Only the hub refusals in rows 10 to 12 need the simulator control API (`acl-demo` client), which is how `tools/demo-m0.sh` scripts the hub; the payments were started through the process API as the channel's service client so the end-to-end id is known, and read back at the edge.

Result: 22 of 22 checks pass, 0 defects opened.

| # | Criterion | Result | Evidence |
|---|---|---|---|
| 1 | Stack healthy, smoke | Pass | `make demo`: `SMOKE PASSED`; `tools/demo-m0.sh` 4 of 4 OK (`pmt_01M9KVT0FAEZDASKQQSZZMYBMW` COMPLETED, AC04 REJECTED, lost status COMPLETED, PDNG COMPLETED) |
| 2 | `GET /v1/payments/fast-participants` | Pass | `200`, 8 banks (`CITISGSG` ... `UOVBSGSG`) |
| 3 | Pay anyone, other bank (S$120.00, DBS 0123456789) | Pass | `pmt_01M9KVWG96NXQCT74MX8SPM1K3` COMPLETED, `SG_FAST_ACCOUNT` |
| 6 | Idempotent replay | Pass | same `Idempotency-Key`: both calls returned `pmt_01M9KVWG96NXQCT74MX8SPM1K3` |
| 7 | Saved payees: add, replay, rename, delete, list | Pass | add `201 newPayee=true`; replay same key and token `201`, same `payeeId` `pye_01M9KWW098288GKTANZ0FNTDVQ`; rename `200`; delete `200`; list no longer shows the deleted payee |
| 11 | S$1,000 step-up | Pass | `pmt_01M9KWW0BRWPT7C3PY9TC71VGJ`: `PENDING_AUTH` x5, verify, sign `202`, `COMPLETED` |
| 12 | PayNow proxy pay (+6591112222, S$25.00) | Pass | `tools/demo-pay-proxy-qr.sh`: `OK: 1 proxy pmt_01M9KVVFQPKYMEXYAJATP3WA92 ... COMPLETED` |
| 15 | QR demo: fixed amount, mismatch refusal, SGQR label | Pass | `OK: 2 QR pmt_01M9KVVJYM1T4M8XS7ZX0PX0WJ ... COMPLETED, status shows SGQR`; `OK: 3 QR amount mismatch pmt_01M9KVVP47R9FDKEYH9EPJEWEW REJECTED QR_AMOUNT_MISMATCH` |
| 16 | Cross-customer | Pass | rohan reads satish's payment `pmt_01M9KWW0BRWPT7C3PY9TC71VGJ`: `404`, same as an unknown id; step-up on it `404`; satish's payee `404 PAYEE_NOT_FOUND`; rohan's payee list shows only his own (`SP Services Ltd`); confirms satish's `pxl_01M9KWY5Z29R1ZK9NGMG6SM8AH` `404`; pays with it `REJECTED PROXY_LOOKUP_MISMATCH` |
| 4/5 | #450 own-bank pay to `100-300001-5` | Pass | `pmt_01M9KVWD2RSCEFYEKX8BGXB2YQ` COMPLETED, type `SG_FAST_ACCOUNT`, creditor `100-300001-5` / `HORUSSGSG` |
| 10 | #451 NAME_MISMATCH wording | Pass | `pmt_01M9KVYBY9DZYR3PSDE2EJ7PH1` (hub BE01): `REJECTED`, `reasonCode NAME_MISMATCH`, "The name does not match the account. No money moved. Check the name and try again." |
| 13 | #452 PayNow link | Pass | step-up `PROXY_REGISTER`, `POST /v1/payments/proxy-registrations` `201`, `maskedProxy ****4567`, `maskedName S***** K****`, `registrationId ppr_01M9KW5E91F9AC4XAMFMEK62ZT` |
| 13 | #452 link again | Pass | `409 PROXY_ALREADY_REGISTERED` |
| 14 | #452 remove | Pass | `DELETE` `204`, list `{"registrations":[]}` |
| 8 | #453 first payment to a new payee, S$30 | Pass | `pmt_01M9KVZECSV3JG3J9HTAFFZ53E`: `PENDING_AUTH` x8, sign `202`, `COMPLETED`; payee `newPayee` now `false`; the next S$30 to it `pmt_01M9KVZYMM8EQPC9CBTHHZXNMW` COMPLETED with no step-up |
| 4 | Name check returns a masked name | Pass | `GET .../own-bank-accounts/100-300001-5/holder-name`: `200`, `Cache-Control: no-store`, `{"holderName":"Rohan N***"}` |
| 10a | Sensitive hub refusal reaches the client generically | Pass | the simulated hub can refuse with `FRAD` (`pmt_01M9KVYPB31YP924JJPXX315TT`), `RR04` (`pmt_01M9KVYRGBB8TD9HVE74N5MS1A`) and an unlisted code `MS03` (`pmt_01M9KVYYT41KFTXV88TXNY52P6`): each `REJECTED`, `reasonCode PAYMENT_DECLINED`, "The payment could not be completed. No money moved. Please contact us if you need help." No hub code or text in the answer |
| 10b | Over-limit payment wording | Pass | S$5,000 `pmt_01M9KWH4ZM2NAPY5D5H8692CMD`: `REJECTED LIMIT_EXCEEDED`, "This payment is over your limit. No money moved. Lower the amount or change your limit in Settings." |
| 10c | rohan uses satish's `payeeId` | Pass | satish's payee `pye_01M9KW20NF3ENVF8H6TZF0HW15`: rohan's S$30 payment with it ends `PENDING_AUTH` (`pmt_01M9KW24TB810KHGNZQ1ZVQV60`); after satish's first payment cleared the payee (`newPayee=false`) rohan's second payment `pmt_01M9KW2ZNWVWK8RAJHHE65YZHB` still `PENDING_AUTH`. Step-up never skipped; his read of the payee is `404` |
| 9 | Payee changes write an audit event | Pass | `customer.cus_payee_audit` for payee `pye_01M9KVZA3PXC7MBH7VS9VWV8ZS`: `ADDED` (PASSKEY, sup_ ref), `FIRST_PAYMENT_RECORDED`, `RENAMED` ("from 11 to 10 characters", no name stored), `DELETED` (PASSKEY), actor `C-1001`. Outbox events `customer.payee.added.v1` x2, `renamed.v1` x1, `deleted.v1` x1 |
| 17 | customer-web against the real BFF | Pass | the edge serves the app built from this code; Playwright (chromium, 1440x900) signed in as satish at `http://localhost:8080`: PayNow ID `+65 9111 2222`, name `T** W** M***`, `POST /v1/payments` `202`, final "Sent" screen S$25.00 (`SETTLED` in `pay_order`); QR (Kopi Corner payload of `tools/demo-pay-proxy-qr.sh`): name `KOPI CORNER PTE LTD`, `202`, final "Sent" screen S$12.50 (`SETTLED`). Neither asked for step-up (under the threshold) |
| 7b | Contract test, fresh stubs | Pass | `mvn -q install -DskipTests` in `process/payment-process`, then `mvn -q -Dtest=PaymentProcessContractTest verify` in `experience/payments-bff`: exit 0, `Tests run: 11, Failures: 0, Errors: 0`; `aPaymentMadeFromAScannedQrReadsBackAsSgqr` passes. Note: `tail -8` shows only WireMock log lines, the verdict is in `target/surefire-reports` |

Screenshots (1440x900, taken after the payment settled):
- `docs/acceptance/m1-screens/paynow-id-sent-1440x900.png`
- `docs/acceptance/m1-screens/qr-sent-1440x900.png`

### Notes from the re-run
- Row 18 (elapsed days) still belongs to Tiến and Mai.
- Limits met while testing, all by design: the edge allows 5 sign-ins, payments and step-up submissions a minute (`429 RATE_LIMITED`), and iam allows 10 new step-up challenges per customer in 15 minutes (`429 STEP_UP_RATE_LIMITED`). A retry inside the window is refused again; the probes were paced around it.
- An earlier repeated PayNow link in this run answered `422 IDEMPOTENCY_KEY_REUSE_MISMATCH` once; it came from a shell helper that reused request keys across calls and did not reproduce with unique keys (`409 PROXY_ALREADY_REGISTERED`, above). Not opened as a defect.
- Deleting satish's payee as rohan with a made-up step-up token answers `422` (token checked first), a read answers `404`. No data is shown either way.
- Single tenant only (`bank-a`); cross-tenant isolation was not exercised here.
