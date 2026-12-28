# Overseas payments

Satish sees a firm exchange rate and the fees before he confirms, then pays a PayNow recipient in India, Malaysia or Thailand, or sends a SWIFT remittance, and follows it. API: [payments openapi](../../../services/payments/api/openapi.yaml), [payments-bff openapi](../../../experience/payments-bff/api/openapi.yaml).

## What it does

- **Firm quote.** `POST /v1/payments/fx-quotes` returns a rate for one customer, debit account and amount, used by one order. The hold is 60 seconds for PayNow and 120 seconds for bank transfer (D-133). An order whose quote ran out before the hub submission ends `REJECTED` with `FX_QUOTE_EXPIRED`, releases the limit, and sends nothing.
- **PayNow cross-border** (`SG_XB_PAYNOW`). A corridor cap applies on the converted amount. Over the cap the payment is refused with `CORRIDOR_CAP_EXCEEDED`, and the customer is offered bank transfer as a plain link, never as a way around the cap (D-132).
- **SWIFT** (`SG_SWIFT_OUT`). The customer chooses who pays the fees (`OUR`, `SHA`, `BEN`) and gives a purpose. The beneficiary details depend on the corridor, such as a US ABA routing number or an Indian IFSC.
- **Signing.** The beneficiary is shown masked (`A*** K*** ***9012`). A signature binds to a keyed digest of the whole creditor (ADR-0014), so the customer signs exactly what was shown. A changed view is refused with `409 CASE_CHANGED`.
- **Tracking.** At most four steps: Sent, In progress, At another bank, Credited. A late payment shows "We are looking into it" and opens a repair case. An open tracking page updates by itself when a new step arrives. A screening hold is never shown (D-137).

## Configure it

| Setting | Default | Effect |
|---|---|---|
| `corridors` | `profiles/bank-a/profile.yaml`, mirrored in `payments.overseas` | Countries, currencies, purposes, caps, quote holds, fee table with start dates. No corridor means no overseas route |
| `payments.overseas.quote-validity-ceiling` | `PT3M` | Longest quote hold, whatever a route sets |
| `PAYMENTS_OVERSEAS_MAX_OPEN_QUOTES` | see `application.yml` | Open quotes per customer |
| `PAYMENTS_OVERSEAS_SWEEP_ENABLED`, `_INTERVAL` | `true` | Looks at overdue orders |
| `PAYMENTS_CREDITOR_KEYS_FILE`, `PROCESS_CREDITOR_KEYS_FILE` | none | One key file, same keys in both services, readable by those two only. With no file an overseas order is refused `503 CREDITOR_BINDING_UNAVAILABLE` |
| `PAYMENTS_BILL_REFERENCE_KEY`, `PROCESS_BILL_REFERENCE_KEY` | none | Seals the beneficiary at rest; it is dropped when the order ends |
| `purposes` per corridor | profile | What the customer picks from, in the order listed: Family support first, Other last (D-154). A bank's own list is merged with the shipped one, so it must name every shipped code. A code it leaves out is still offered, after the bank's own and so after Other |
| `purposeRequired` per corridor | profile | PayNow India asks no purpose; SWIFT asks for one (D-131) |

`tools/gen-dev-creditor-keys.sh` writes dev keys and compose mounts them. Rotation is in the `payments` README, section "Creditor-binding keys".

Fees, caps and purposes in the repository are demo placeholders marked `demo: true` (PayNow cap S$1,000.00 a day; SWIFT fees OUR 35.00, SHA 15.00, BEN 0.00). They are not a price list. The real levels are the product owner's decision (D-134).

## Run it

`tools/demo-m6.sh` needs a fresh stack. It moves the hub's clock forward two days and the clock never goes back, so a second run stops with `FAIL: the hub's clock is ... ahead of real time`. Reset before it with `make demo-reset`, and reset again before you run another script.

First run on a fresh stack:

```
OK: 1 SWIFT  USD 1,000.00 quoted at 1.34560000, fees [{"chargeBearer":"OUR","total":138060},{"chargeBearer":"SHA","total":136060},{"chargeBearer":"BEN","total":134560}]
OK: 2 PayNow INR 50,000.00 quoted, converted {"currency":"SGD","amountMinor":80500}, valid until 2026-12-22T15:51:54.145253619Z
OK: 3 cap    a rate over the corridor cap is refused with CORRIDOR_CAP_EXCEEDED
OK: 4a order  pmt_01MAF75M21NNGAM53MRYD18PGP SWIFT USD 1,000.00 for S$1360.60 (SHA), same key returned the same payment, beneficiary shown A*** K*** ***9012, US
OK: 4b sign   a stale view was refused with 409 CASE_CHANGED; the confirmed view was signed with Face ID
OK: 5 expired pmt_01MAF76JKYFTJFF5H5BN6WBCB5 REJECTED FX_QUOTE_EXPIRED: The rate has run out. Nothing was sent. Get a new rate and confirm again.
OK: 6 track   SENT > AT_INTERMEDIARY > CREDITED after the hub clock moved two days
exit 0
```

Second run on the same stack:

```
FAIL: the hub's clock is 172921 s ahead of real time (an earlier run of this script moved it, and it never goes back). Start a clean stack: docker compose -f deploy/compose.yml down -v && make demo-up
exit 1
```

## Limits

- The demo's rate, fees and corridor caps are placeholders, not bank values.
- SWIFT is due five working days after it was sent, on the bank calendar. PayNow is due after `PT60M`.
- A schedule is not allowed for an overseas type.
- The customer never sees a raw hub status, a digest or a full account number in any answer.
- An overseas payment sent past its deadline shows first in the repair queue with a red dot (D-130).
