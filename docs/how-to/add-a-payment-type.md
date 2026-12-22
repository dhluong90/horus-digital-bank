# How to add a PayNow payment type without code

For a bank configurator. Result: a new way to pay (the example is a family allowance) shows in the method list, has its own limit and wording, and is paid by the same payment process as every other payment. No Java, BPMN or TypeScript changes. Background: ADR-0009.

The example adds `SG_FAMILY_ALLOWANCE`, shown to the app as `FAMILY_ALLOWANCE`: a PayNow payment to a mobile number the customer has name-checked, at most S$500 a payment and S$2,000 a day.

This guide covers a type that pays a PayNow proxy (creditor kind `PROXY`). Other creditor kinds, such as an account at another bank or a biller, still need their own channel validation in the app.

## What you change

Six lines in five places. Each one is configuration that ships with the service it belongs to.

| # | File | Change |
|---|---|---|
| 1 | `profiles/bank-a/profile.yaml` | Add the type under `paymentTypes` and raise `version` by one. |
| 2 | `process/payment-process/src/main/resources/application.yml` | Add it under `payment-types` with `method-kind` and `creditor`. |
| 3 | `services/payments/src/main/resources/application.yml` | Add it under `payment-types` with its service level and, from S$3,000, `signature-required-from`. |
| 4 | `experience/payments-bff/src/main/resources/application.yml` | Add the channel type under `methods.channel-types` and list it under `methods.proxy-types`. |
| 5 | `process/payment-process/src/main/resources/rules/pay-limits.yaml` | Add a row with the limit and the wording of the type. |

The listed step-up rows in `pay-step-up.yaml` treat the new type like `SG_P2P` (a confirmation for a new payee, a signature from S$3,000). A type left out of that file always asks for a confirmation, which is the safe default.

## Steps

1. Add the type to the profile.

   ```yaml
   SG_FAMILY_ALLOWANCE: { family: payment-order, serviceLevel: INSTANT, creditorKinds: [PROXY], methods: [PAYNOW_MOBILE], nameCheck: REQUIRED, schedule: ONE_OFF, limits: { daily: { currency: SGD, amountMinor: 200000 } } }
   ```

2. Start the type in the process, with the same creditor check as PayNow.

   ```yaml
   SG_FAMILY_ALLOWANCE: { method-kind: PAYNOW_MOBILE, creditor: PROXY }
   ```

3. Tell payments its service level and signature floor. The floor must not be above S$3,000, the step-up catch-all; `StepUpFloorContractTest` fails the build if it is.

   ```yaml
   SG_FAMILY_ALLOWANCE: { service-level: INSTANT, name-check: REQUIRED, signature-required-from: "3000.00 SGD", schedule: ONE_OFF }
   ```

4. Offer it in the app. The first line is the channel type the app sends and the profile type behind it; the second marks it as paid like a PayNow proxy.

   ```yaml
   channel-types:
     FAMILY_ALLOWANCE: SG_FAMILY_ALLOWANCE
   proxy-types: [FAMILY_ALLOWANCE]
   ```

5. Give it a limit and wording. A row of `pay-limits.yaml`, before the catch-all rows:

   ```yaml
   - id: LIM-FAMILY-ALLOWANCE
     when: { paymentType: "== 'SG_FAMILY_ALLOWANCE'" }
     then:
       outcome: "'ALLOW'"
       dailyLimit: "2000 SGD"
       perTxnLimit: "500 SGD"
       limitType: "'SG_FAMILY_ALLOWANCE'"
       reasonCode: "'OK'"
       reasonMessage: "'Within the family allowance limit of S$500 a payment.'"
   ```

   To change another type, edit its row in the same way. The example lowers `LIM-P2P-RETAIL-PWA` to S$800 a payment and rewrites its message.

6. Validate and record the change.

   ```
   tools/apply-profile.sh --check profiles/bank-a/profile.yaml
   tools/apply-profile.sh --emit-audit profiles/bank-a/profile.yaml
   ```

   `--check` refuses a type with no `creditorKinds`, an undefined method or an undefined service level, and names the line. `--emit-audit` prints one `profile.applied.v1` event (profile, version, SHA-256 of the file, the payment types, who applied it, UTC time). The deployment pipeline stores it with the release record.

7. Open a reviewed pull request with the five files. The CI `java` job pays the new type end to end (`OtherBankPaymentFlowTest`, `ProxyQrPaymentApiTest`, `CustomerRoutesApiTest`) and the `profile` job runs the apply check.

## What the customer sees

`GET /v1/payments/methods` lists `FAMILY_ALLOWANCE` after the types before it, `available: true` when the profile has the type on and an operator has not switched it off. The app sends `type: FAMILY_ALLOWANCE` with the `lookupId` of the name check to `POST /v1/payments`. A payment read back shows `PAYNOW_PROXY`, because the list of read-back values is fixed.

## Limits of this guide

- A type is switched off with the operator kill switch of payments, not by deleting these lines while payments are in flight.
- The profile line `limits.daily` documents the figure; the row in `pay-limits.yaml` is what the process applies, so change both together.
