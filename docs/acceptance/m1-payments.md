# M1 acceptance record: Transfers, Pay Anyone in Singapore (#298)

Run on 11 Dec 2026 (UTC) by Tín (QA) against `main` at `c99ebd0`. Real stack: `make demo` (all images rebuilt from this commit, volumes dropped, Keycloak recreated with the #446 realm), every call through the edge on `localhost:8080` with the customer session cookie. No stand-in. For the cross-customer checks a second Keycloak user, `rohan` (C-1002), was created by hand through the admin API (the demo realm holds only `satish`).

Result: 9 pass, 4 fail (defects open), 1 pending a decision, 2 not verified or not run.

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
