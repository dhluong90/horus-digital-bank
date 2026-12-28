# How to add a PayNow payment type without code

For a bank configurator. Result: a new way to pay (the example is a family allowance) shows in the method list, has its own limit and wording, and is paid by the same payment process as every other payment. For a type like this one, the customer app, the Java code and the BPMN need no change, once the one-time extension point below is in place. The back office needs one line of TypeScript: the label of the type in `channels/back-office-web/src/i18n/en.ts`. `PaymentTypeControlParityTest` fails without it. Background: ADR-0009.

**What this guide does not claim.** The first PayNow type added this way needed one Java change, the `payments-bff.methods.proxy-types` setting (a channel type that is paid like `PAYNOW_PROXY`, checked at start-up). That was a one-time extension point, made once and merged with this guide. Showing such a type in the app needed one more code change (#682): the setting `payments-bff.methods.names`, and an app that opens its PayNow screens for any type the bank says is paid like PayNow. A new creditor kind (an account at another bank, a biller, a beneficiary abroad) is not covered: it still needs code for its channel validation and its creditor check.

The example adds `SG_FAMILY_ALLOWANCE`, shown to the app as `FAMILY_ALLOWANCE`: a PayNow payment to a mobile number the customer has name-checked, at most S$500 a payment and S$2,000 a day.

This guide covers a type that pays a PayNow proxy (creditor kind `PROXY`). Other creditor kinds, such as an account at another bank or a biller, still need their own channel validation in the app.

## What you change

Six files. The first five are configuration that ships with the service it belongs to; the sixth is a label in the back office.

| # | File | Change |
|---|---|---|
| 1 | `profiles/bank-a/profile.yaml` | Add the type under `paymentTypes` and raise `version` by one. |
| 2 | `process/payment-process/src/main/resources/application.yml` | Add it under `payment-types` with `method-kind` and `creditor`. |
| 3 | `services/payments/src/main/resources/application.yml` | Add it under `payment-types` with its service level and `signature-required-from` (the same as `SG_P2P`, S$1,000: never above the threshold of the matching `pay-step-up` row, which `StepUpFloorContractTest` checks). |
| 4 | `experience/payments-bff/src/main/resources/application.yml` | Add the channel type under `methods.channel-types`, list it under `methods.proxy-types` and give it the bank's name under `methods.names`. |
| 5 | `process/payment-process/src/main/resources/rules/pay-limits.yaml` | Add a row with the limit and the wording of the type. |
| 6 | `channels/back-office-web/src/i18n/en.ts` | Add the label `paymentType.<TYPE>`, different from every other label, so an operator can tell the types apart. `PaymentTypeControlParityTest` fails without it. |

Every control rule set lists payment types by name: `pay-eligibility` (KYC overdue, basic-only, junior account), `pay-account-validation` (SGD account), `pay-cooling-off` (new-payee cap and step-up), `pay-step-up`, `pay-screening`, and the customer self-limit list `payments.customer-limits.limit-types`. Add the new type to every list that names `SG_P2P`, or the type skips that control. `PaymentTypeControlParityTest` (`process/payment-process`) fails the build when a proxy type of any profile in `profiles/` is missing from one of them, and when a profile has a type with no classification. The scam rule sets have no type condition and apply to every type.

The listed step-up rows in `pay-step-up.yaml` treat the new type like `SG_P2P` (a confirmation for a new payee whatever the amount, which payments enforces too, a signature from S$3,000). A type left out of that file always asks for a confirmation, which is the safe default.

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
   SG_FAMILY_ALLOWANCE: { service-level: INSTANT, name-check: REQUIRED, signature-required-from: "1000.00 SGD", schedule: ONE_OFF, proxy-methods: [PAYNOW_MOBILE] }
   ```

   `proxy-methods` lists the PayNow kinds the type takes (`PAYNOW_MOBILE`, `PAYNOW_NRIC`, `PAYNOW_UEN`, `SGQR`) and must equal the `methods` of the profile row; `ProxyKindsMatchProfileTest` fails the build if not. Leave it out and the type takes no PayNow payee; an empty list stops the service from starting. Payments gives the list on `GET /api/v2/payment-types` as `proxyMethods`.

4. Offer it in the app. The first line is the channel type the app sends and the profile type behind it; the order of the lines is the order on the Pay page, so put a PayNow type right after `PAYNOW_PROXY`; `proxy-types` marks it as paid like a PayNow proxy; `names` is the name the customer reads. The app offers the kinds of proxy that payments gives for the type; a type with none is not shown. The service does not start when a type in `proxy-types` has no name of 1 to 40 characters. It also does not start when the payment type behind it belongs to a built-in type or to another type in `proxy-types`: the name applies to every payment of that payment type, so `SCHOOL_FEES: SG_P2P` would rename all PayNow payments. The one exception is a shipped added type that the bank leaves out of its `proxy-types`: it no longer gives a name, so a type of the bank's own may use its payment type.

   ```yaml
   channel-types:
     FAMILY_ALLOWANCE: SG_FAMILY_ALLOWANCE
   proxy-types: [FAMILY_ALLOWANCE]
   names:
     FAMILY_ALLOWANCE: Family allowance
   ```

   Settings a bank keeps outside the shipped file merge with it: `channel-types` and `names` are maps, so leaving a type out does not remove it. `proxy-types` is a list and replaces the shipped one, so name every added type the bank wants in it. To take a shipped added type, such as Family allowance, off the Pay page, leave it out of the bank's `proxy-types`. If it stays there, the row shows as "Not available at your bank" while payments has the type switched off, and there is no row when payments does not list the type.

   Upgrade note: release `payments` before `payments-bff` (contract 0.27.0). A `payments` from before `proxyMethods` keeps PayNow and QR working as before, but an added type has no row until `payments` is upgraded.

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

   A change to an existing row does not need a build. On a running stack, the rule engine takes a new `pay-limits` version through its import, request-publish and approve routes, with a second person approving (`/api/bpm/rules/v1/rule-sets/pay-limits`, cockpit users `maker` and `checker` on the dev profile only). `tools/demo-payments.sh scene config-change` plays it: a payment goes through, the daily limit of the type is lowered to S$10 by a new version of the rule set, the next payment is refused, and the original version is published again.

6. Validate and record the change.

   ```
   tools/apply-profile.sh --check profiles/bank-a/profile.yaml
   tools/apply-profile.sh --emit-audit profiles/bank-a/profile.yaml
   ```

   `--check` refuses a type with no `creditorKinds`, an undefined method or an undefined service level, and names the line. It also refuses a profile whose `limits.daily` for a type differs from the literal `dailyLimit` of the `pay-limits.yaml` row with the same `limitType` (`DAILY_LIMIT_DISAGREES`). `--emit-audit` prints one `profile.applied.v1` event (profile, version, SHA-256 of the file, the payment types, who applied it, UTC time). Nothing stores the event yet: the operator prints it and attaches it to the release record until an immutable audit store takes it (a follow-up). `appliedBy` is the local user name and is weak evidence; the approver of the change (maker-checker) is recorded in the pull request and the release record.

7. Open a reviewed pull request with the six files. The CI `java` job pays the new type end to end (`OtherBankPaymentFlowTest`, `ProxyQrPaymentApiTest`, `CustomerRoutesApiTest`) and the `profile` job runs the apply check.

## What the customer sees

`GET /v1/payments/methods` lists `FAMILY_ALLOWANCE` in the place its line has in `channel-types` (right after `PAYNOW_PROXY`), `available: true` when the profile has the type on and an operator has not switched it off. The entry also carries `displayName: Family allowance`, `paidLike: PAYNOW_PROXY` and `proxyMethods: [PAYNOW_MOBILE]`. The Pay page shows a row with that name, which opens the PayNow screens under it and takes a mobile number only. The amount, review and result screens name the type, and a refusal for a limit says the limit is that type's. The app hides a type it has no screen for when `paidLike` or `proxyMethods` is missing or has no value it knows. Activity, the receipt on screen and Limits show the same name; the receipt saved as text names no payment type. The app sends `type: FAMILY_ALLOWANCE` with the `lookupId` of the name check to `POST /v1/payments`. A payment read back shows `type: PAYNOW_PROXY`, because the list of read-back values is fixed, and `channelType: FAMILY_ALLOWANCE` beside it, taken from the same configuration. A payment refused for its daily limit says which limit applied and what is left today, from the figures of the pay-limits row of the type.

## Limits of this guide

- The names and the direct-debit setting apply to every bank that one `payments-bff` deployment serves.
- The app offers only the kinds of proxy a type takes, and payments checks them again: an order whose name check is of another kind is refused with `422 PROXY_KIND_NOT_ALLOWED` before any money is held.
- A type is switched off with the operator kill switch of payments, not by deleting these lines while payments are in flight.
- The operator can switch the new type off as soon as steps 2 and 3 are done. It reads the label of file 6, for example `'paymentType.SG_FAMILY_ALLOWANCE': 'Family allowance'`. If `payments` knows the type by a second name, add that name to `payments.kill-switch.aliases`. An operator block uses the same names. `PaymentTypeControlParityTest` fails until the form and the check know the type.
- Add the row's `limitType` to `payments.limit-types` in `services/payments/src/main/resources/application.yml`; otherwise a bank cap on it is refused.
- If the row's `limitType` is not the payment type itself, name the pair in `payments.limit-type-aliases`; otherwise a bank cap on the type has no effect. `PaymentTypeControlParityTest` fails until both are there.
- The profile line `limits.daily` documents the figure; the row in `pay-limits.yaml` is what the process applies, so change both together.
