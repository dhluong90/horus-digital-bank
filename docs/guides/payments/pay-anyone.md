# Pay anyone

Satish pays an account in the bank, an account at another bank in Singapore, a PayNow proxy or an SGQR code, and keeps a list of payees. All of these are one Payment Order v2 with a different payment type. API: [payments openapi](../../../services/payments/api/openapi.yaml), [payments-bff openapi](../../../experience/payments-bff/api/openapi.yaml).

## What it does

| Way to pay | Payment type | How the payee is checked |
|---|---|---|
| Own account | `INTERNAL_TRANSFER` | Account facts from the core |
| Account at another bank | `SG_FAST_ACCOUNT` | FAST participant and account format; the hub chooses FAST or MEPS+ |
| PayNow mobile, NRIC or UEN | `SG_P2P` | Name check: the customer sees the registered name, masked, and confirms before paying |
| SGQR or PayNow QR | `SG_P2P` | The QR is decoded and its amount and reference are fixed |
| Account at Harbour Bank | own-bank payee | The holder name is shown masked, only for an account that can be paid |

A payee is saved with a name. A payee is known when the customer has saved it and has already confirmed a payment to it. Every other payee is new, and a payment to a new payee asks the customer to confirm it is them (step-up), whatever the amount. A payee that is not saved is new each time, and so is a scanned or pasted QR. The customer's own accounts need no confirmation, and bills follow their own rule.

```mermaid
sequenceDiagram
  autonumber
  participant App as Customer app
  participant BFF as payments-bff
  participant Proc as payment-process
  participant Pay as payments
  participant Hub as payment hub
  App->>BFF: POST /v1/payments/proxy-lookups
  BFF->>Pay: resolve proxy
  Pay->>Hub: lookupProxy
  Hub-->>Pay: masked registered name, lookupId
  Pay-->>BFF: masked registered name, lookupId
  BFF-->>App: masked registered name, lookupId
  App->>BFF: POST /v1/payments (type PAYNOW_PROXY, lookupId)
  BFF->>Proc: start payment, exchanged token
  rect rgba(46,125,50,0.12)
    Note over Proc,Pay: TX 1: create order, reserve limit
    Proc->>Pay: create and validate order
  end
  alt payment to a new payee
    Pay-->>App: PENDING_AUTH, "Confirm it's you"
    App->>BFF: step-up token
    BFF->>Proc: deliver token
    Proc->>Pay: sign order
  end
  Pay->>Hub: submit once, outside any transaction
  Hub-->>Pay: settled or rejected
  Note over Pay,Hub: no hub answer: query the status, never resubmit
```

## Configure it

| Setting | Where | Default | Effect |
|---|---|---|---|
| `paymentTypes` | `profiles/bank-a/profile.yaml` | per bank | Which types exist, their creditor kinds, name check and limits |
| `payments-bff.methods.channel-types` | payments-bff `application.yml` | profile types | The ways to pay the app lists (`GET /v1/payments/methods`) |
| `payments-bff.methods.names` | payments-bff `application.yml` | none | The bank's name of each type in `proxy-types`; each one needs a name |
| `payments-bff.methods.direct-debits` | payments-bff `application.yml` | `true` as shipped, off if not set | Whether the app shows Direct debits; keep it equal to `features.directDebits` of the profile |
| `PAYMENTS_PROXY_LOOKUP_VALIDITY` | payments | `PT15M` | How long a confirmed name check can be used |
| `PAYMENTS_PROXY_LOOKUP_MAX`, `_WINDOW` | payments | `10`, `PT1M` | Name checks one customer may make per window; the next gets `429 PROXY_LOOKUP_RATE_LIMITED` |
| `PAYMENTS_PROXY_LOOKUP_TENANT_MAX` | payments | `1000` | Name checks all customers of a tenant may make together |
| `PAYMENTS_PROXY_RECHECK_MAX` | payments | `3` | Payee re-checks at the hub when an order is submitted |
| `PAYMENTS_ON_US_BANK_CODES` | payments and payment-process, the same value (`ownBankCodes` of the bank profile) | `HORUSSGSG` | The bank's codes at the hub; a proxy resolving to one is on-us |
| `payments.proxy-lookup.methods` | payments | `PAYNOW_MOBILE`, `PAYNOW_NRIC`, `PAYNOW_UEN` | Maps a profile method to a proxy type |

The step-up thresholds are rule data, not code: `process/payment-process/src/main/resources/rules/pay-step-up.yaml`. By default a new payee asks for a confirmation whatever the amount, a known payee from S$1,000.00, and S$3,000.00 asks for a signature (S$10,000.00 for an internal transfer). The product owner replaces these through maker-checker.

## Run it

Sign in as Satish and read the ways to pay (stack from the [guide start](README.md#start-the-demo-stack)):

```
curl -s -c /tmp/jar -H 'Content-Type: application/json' \
  -d '{"username":"satish","password":"Satish-demo-1"}' localhost:8080/v1/sessions -o /dev/null -w '%{http_code}\n'
curl -s -b /tmp/jar localhost:8080/v1/payments/methods | jq -c '.data[] | {type, available}'
```

```
201
{"type":"OWN_TRANSFER","available":true}
{"type":"SG_FAST_ACCOUNT","available":true}
{"type":"PAYNOW_PROXY","available":true}
{"type":"SGQR","available":true}
{"type":"SG_XB_PAYNOW","available":true}
{"type":"SG_SWIFT_OUT","available":true}
{"type":"FAMILY_ALLOWANCE","available":true}
```

The first line is the sign-in status. The edge allows 10 commands (POST) a minute per caller and then answers `429 RATE_LIMITED` with "Retry after N seconds"; wait and repeat.

The scripted M1 runs are not part of this guide. Two older scripts fail on `main` of 22 Dec 2026 after a `make demo-reset`: `tools/demo-pay-proxy-qr.sh` ends `FAIL: proxy payment: {"status":"REJECTED","reasonCode":"PAYMENT_DECLINED"}`, and `tools/demo-step-up.sh` passes its first check and then ends `FAIL: expired payment: {"status":"REJECTED","reasonCode":"DUPLICATE_NOT_CONFIRMED"}`. They predate the M2 controls (repeat-payment warning, cooling-off). The M2 script covers those controls; a rewritten M1 script is not built.

## Limits

- The registered name is shown masked (`TAN W** M***`) and never cached.
- An unknown proxy and one that cannot be name-checked give the same `422 PROXY_NOT_FOUND`, so the answer cannot be used to probe the directory.
- Own-bank holder names show only for an account in a payable status with no blocking restriction; every other account gets one identical `422 ACCOUNT_NAME_UNAVAILABLE`.
- A slow hub on the name check answers `504 NAME_CHECK_TIMEOUT`, an unreachable one `503 NAME_CHECK_UNAVAILABLE`. Nothing is sent and no money is held.
- The name of an account at another bank is sent to the hub; it is not checked with the other bank yet (#362).
- A customer registers or removes their own PayNow mobile number or NRIC with a step-up (`POST /v1/payments/proxy-registrations`). Payments registers a mobile number or an NRIC; a UEN is not registered here.
- The beneficiary details of an order are never logged and are masked in every answer.
