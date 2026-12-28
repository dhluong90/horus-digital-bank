# payment-process

Runs the `payment-order` process on the HORUS Process Engine and applies the `pay-limits` rule set of the HORUS Rule Engine, then drives `payments` (Payment Order v2), which hands the order to the bank's payment hub. Port 8081 (internal; not routed at the edge). Own database schema `payment_process`: the engines' prefixed tables plus `pp_payment_case`.

Flow of an internal transfer: record the case, create the v2 order, check eligibility and the accounts, validate the order, evaluate `pay-limits` (over the daily limit: reject, nothing reserved), reserve the limit, authorise the order, then `pay-hub-submit-v1`: submit to the hub once and wait for `payments.order.settled.v2` or `payments.order.failed.v2`. The wait reads the order every tick (an engine beat of 5 s checks whether the tick is due); after the status timeout it queries the hub, and after the last query it marks the order UNKNOWN and parks the case in repair. An order that was never submitted goes to repair after the status timeout (`HUB_NOT_SUBMITTED`). A PDNG order (`hubPending`) is not queried; it goes to repair only after the pending deadline. A refusal at authorise or a hub failure releases the limit reservation and rejects the case. This process posts nothing to a ledger. Every start is idempotent on `Idempotency-Key`.

## Payment types

The types this process runs are configuration (`payment-process.payment-types` in `application.yml`, from the bank profile's `paymentTypes`). There is no code branch per type. A type that is not listed answers `422 PAYMENT_TYPE_INACTIVE`.

| Type | Who is paid | Creditor in the command | Creditor check in `pay-account-validation-v1` |
|---|---|---|---|
| `INTERNAL_TRANSFER` | Another account of the customer here | `creditorAccountId` | Ledger account facts (`ON_US_ACCOUNT`) |
| `SG_FAST_ACCOUNT` | An account at another bank in Singapore | `creditorAccount`: `accountNumber`, `bankCode` and the `name` the customer typed | FAST participant and account format (`FAST_ACCOUNT`) |
| `SG_P2P` | A PayNow proxy or a scanned SGQR (#437) | `proxyLookupId` of the confirmed name check, and `qrPayload` for a QR; no account | The proxy lookup is confirmed in payments (`PAYNOW_*`) |
| `SG_XB_PAYNOW`, `SG_SWIFT_OUT` | A beneficiary abroad on a firm FX quote (M6, #334, #335) | `creditorAccount` with `kind` `OVERSEAS`: `country`, `beneficiary`, `bank`, `quoteId`, `creditAmount`, `chargeBearer`, `purposeCode`; no `creditorAccountId` | None at this bank: payments checks the corridor, the quote and the beneficiary (`OVERSEAS`) |

A proxy or QR order quotes the lookup to payments; if payments refuses it (`QR_AMOUNT_MISMATCH`, `QR_REFERENCE_MISMATCH`, `QR_EXPIRED`, `PROXY_LOOKUP_MISMATCH` and so on) no order exists there and the case ends `REJECTED` with that code. The `qrPayload` waits in `prc_qr_payload` (V8) under an opaque `qr_ref`; the case, the engine variables and the job inputs hold only that reference. It is deleted when payments has answered the order (accepted or refused); a row an interrupted instance leaves is removed after `horus.payment-process.qr-payload-ttl` (default `PT1H`). It is never logged or returned.

An `SG_FAST_ACCOUNT` order goes to the hub once, like every order; the hub chooses FAST or MEPS+.

- It ends COMPLETED when the hub settles it.
- It ends REJECTED with the hub's reason code (for example `NAME_MISMATCH` from BE01; the ISO code only when the hub gave no canonical one) and the limit reservation released.
- An unknown bank code or a bad account format ends it REJECTED with `BANK_CODE_INVALID` or `ACCOUNT_FORMAT_INVALID` before anything is reserved.
- The typed account is checked before anything is stored: account number 1 to 34 letters or digits, bank code 1 to 11 letters or digits, and a name of 1 to 140 characters (letters, digits, spaces and . , ' / & ( ) -, Unicode form C). Anything else answers `422 VALIDATION_FAILED`.
- The typed name is sent to the hub. A case read returns the name and the account number masked only (`L*** M*** L***`, `***6789`), and logs never print them. The name is not checked with the other bank yet (#362).
- The rule sets treat it exactly as `SG_FAST`, with the same values: the FAST limits of `pay-limits` (retail S$50,000.00 a day and S$20,000.00 a payment), and the scam, screening fail-closed, step-up, cooling-off, eligibility and SGD-account rules.

## Overseas payments (M6, #334, #335)

`SG_XB_PAYNOW` (route `PAYNOW_XB`) and `SG_SWIFT_OUT` (route `SWIFT`) are `payment-types` entries with creditor `OVERSEAS` and a `route`. The route comes from the type, never from the caller; payments refuses an order whose route differs from its profile.

- **Creditor.** `creditorAccount.kind=OVERSEAS` carries the fields of the payments order: `country`, `beneficiary` (name, address, account number, IBAN, proxy), `bank` (BIC, local clearing code such as a US ABA or an Indian IFSC, name), `quoteId` (the firm FX quote, sent to payments as `fxQuoteRef`), `creditAmount`, `chargeBearer` and `purposeCode`. Names, codes and country are checked for shape and size here; the corridor rules (cap, purposes, charge bearers, completeness) are payments'. The beneficiary is sealed in the case (AES-GCM, `PROCESS_BILL_REFERENCE_KEY`) and deleted when the case ends; the process variables hold only kind, route, country and the bank name.
- **Idempotency.** The overseas fields are part of the request fingerprint (hashed, so no personal data sits in the key row): the same key with another beneficiary, country, quote, amount, bearer or purpose answers `422 IDEMPOTENCY_KEY_REUSE_MISMATCH`.
- **Screening.** The beneficiary name with its country, and the bank with its country, are screened on every overseas payment. A missing name or country is a screening error, so a payment with no `creditorAccountId` can never skip the check. The scam step fails closed without name or country.
- **Refusals.** Payments' `FX_QUOTE_*`, `CORRIDOR_*`, `BENEFICIARY_INCOMPLETE`, `PURPOSE_*`, `CHARGE_BEARER_NOT_OFFERED` and `CREDITOR_KIND_NOT_ALLOWED` end the case REJECTED with that code and a fixed customer message. An overseas creditor on another type answers `422 CREDITOR_KIND_NOT_ALLOWED`. A schedule is not allowed for an overseas type.
- **Case reads** return `overseasCreditor` (country, bank, `J*** S***`, `***9012`, `quoteId`, `creditAmount`); never the full beneficiary and never the digest.
- **Creditor digest (ADR-0014).** At accept every text of the creditor is made well-formed, NFC and trimmed of the spaces at both ends (interior spaces stay as typed); a control, format (zero-width, bidirectional), non-U+0020 space, surrogate or unassigned character, and any field the digest does not bind, answers `422 VALIDATION_FAILED`. The process then makes `creditorRef` = `OVERSEAS1:<kid>:<HMAC-SHA256 hex>` over the tenant, the payment id, the payment type and exactly that creditor, under the tenant's active key, stores it with the case and sends it to payments. `GET /process/v1/payments/{id}/creditor` (the BFF only) returns it with the masked view in one read; no case read, log or event carries it. With no key for the tenant an overseas payment answers `503 DOWNSTREAM_UNAVAILABLE` and nothing is started; other types are unaffected. No call changes the creditor, quote or digest of an open case.
- **Daily totals** of the two types are configuration, read by `pay-limits` (see the environment table).

## Step-up wait (#409, ADR-0010)

**Process versions.** Instances already running when a new `payment-order` definition is deployed finish on the definition version they started with; only new payments take the new version.

**Repeat-payment warning (#303).** After `validate-order` and before the limit is reserved, `payment-order` asks `payments` (`GET /api/v2/payment-orders/{id}/duplicate?windowSeconds=`) whether the same customer sent the same payee, amount and type from the same account inside the window, then asks the `pay-duplicate-check` rule set. A repeat keeps the case `PENDING`; the case read shows `duplicate.earlier` (masked payee, amount, time of the customer's own earlier order, nothing else). `POST /process/v1/payments/{paymentId}/duplicate-answer` (scope `svc:payment.duplicate-answer`, idempotent) with `{"confirmed":true}` sends the payment on; `false` ends it `REJECTED` `DUPLICATE_DECLINED`; no answer in time ends it `DUPLICATE_NOT_CONFIRMED`. A later payment of a plan, and a single payment made for a later date, is not asked about on its day: the customer approved it ahead and each date is sent once (D-122). The case's own `ahead` result decides that, no request field does, and the trace shows the row `DUP-APPROVED-AHEAD`. A payment made for today, the first one of a plan included, is still asked about. An answer to a payment that is not waiting is `409 PAYMENT_NOT_WAITING`; another customer's payment is `404`. Settings: `payment-process.duplicate.enabled` (env `DUPLICATE_CHECK_ENABLED`), `answer-timeout` (`DUPLICATE_ANSWER_TIMEOUT`, `PT5M`, at most 30 minutes) and `prompt-retention` (`DUPLICATE_PROMPT_RETENTION`, `P90D`); these mirror `duplicateCheck` in the bank profile. The look-back window (`duplicateCheck.windowMinutes`) lives in `payments` (`payments.duplicate-check.window`); the process never sends it. Every prompt, confirm, decline and expiry is written to the append-only `prc_duplicate_audit` (tenant, payment, event, actor, time) in the same statement as the change; the actor is the customer of the token, or `system:payment-process` / `system:answer-timeout`.

**Step-up or signing (#301).** `pay-step-up` decides one of three outcomes: `NOT_REQUIRED`, `STEP_UP_REQUIRED` or `SIGNING_REQUIRED` (with `authKind` `NONE`, `STEP_UP` or `SIGNING`). The defaults are examples the product owner replaces through maker-checker: step-up for a new payee whatever the amount or from S$1,000.00, signing from S$3,000.00 (S$10,000.00 for an internal transfer). Both go through the same wait below and the same sign at `payments`, whose binding already covers the payment id, debtor account, creditor, currency and amount, so a changed amount is refused at iam. The process keeps the kind in `prc_step_up_requirement` and the case read shows `authentication {kind, reasonCode}` while the payment is `PENDING_AUTH`. The reason is always `CONFIRMATION_REQUIRED`: the answer never says which rule asked or what a threshold is. The rule row that matched stays in the decision log. A payment type the rule set does not list (for example `SG_INTERNAL_THIRD_PARTY`, `SG_BILL`, `SG_XB_PAYNOW`, `SG_SWIFT_OUT`) fails closed: signing from S$3,000.00, step-up below. Requirement rows are deleted on the next insert after `payment-process.step-up.requirement-retention` (env `STEP_UP_REQUIREMENT_RETENTION`, default `P90D`).

After the limit is reserved, `payment-order` asks the `pay-step-up` rule set whether the payment needs the customer's confirmation (for example S$1,000.00 or more to another bank). If not, it goes on to `:authorise`. If so:

1. `payments` moves the order to `PENDING_AUTH` (`requestPaymentOrderAuthorisationV2`) and the process waits for the message `payment.step-up.token`, correlated on the payment id, or for the window to pass.
2. The app's approval reaches `POST /process/v1/payments/{paymentId}/step-up` (through payments-bff). The call checks that the order is in `PENDING_AUTH` and that the value looks like a token, then delivers it: `202`, `409 PAYMENT_NOT_PENDING`, `422 STEP_UP_INVALID` (not a token), `503 STEP_UP_UNAVAILABLE`. It never reads the token's content.
3. The process passes the token to payments `:sign`. **The process never calls iam consume**: payments spends the token with the binding of the stored order. A token iam refuses (`422 STEP_UP_INVALID`) leaves the order in `PENDING_AUTH` and the wait goes on until the window ends; `503 STEP_UP_UNAVAILABLE` is retried by the engine with the same key.
4. When the window passes, the order is expired (`:expire`), the limit reservation is released and the customer gets one message that nothing was sent. The case reads `REJECTED` with `STEP_UP_EXPIRED`, or with `FX_QUOTE_EXPIRED` when the rate ended the wait.

**How long the customer has (#716, D-155).** Five minutes (`STEP_UP_TIMEOUT`), or two hours for a payment the bank let go on (`STEP_UP_AFTER_RELEASE_TIMEOUT`); that customer also gets one message that a payment waits.

- The time starts when the customer is asked, right after the release, and is kept in `prc_step_up_requirement.confirm_by`. Asking again never moves it, and a token that comes later is refused with `409 PAYMENT_NOT_PENDING`.
- The wait always ends `STEP_UP_SEND_MARGIN` before the accepted rate does. If the rate already ended, the customer is not asked and the payment ends unsent.
- Before asking and again before sending, `pay-last-check-v1` reads the customer record, the bank's stops, the name check, the rate and the limits again, and runs `pay-limits` with its present figures. A stop gives the limit back and rejects the order.
- A check that cannot be read, or a customer record with a missing or unknown `status`, `kycState` or `restricted`, is tried 3 times, the first time again after 10 seconds. Then the step waits as an incident until an operator retries it. Nothing is sent, the limit stays reserved, and the retry reads everything again.
- A payment that no longer holds its part of the limit goes to repair: `payments` answers `409 PAYMENT_STATE_CONFLICT` to the check. Nothing is sent.
- The limits count what was reserved up to and including this payment, on the day of its reservation. So a payment that fitted when it was made is stopped only when a limit was lowered, and one confirmed after midnight still counts on the day it was reserved.
- With the new-device cooling-off on, the device that started the payment may confirm it; another one only when its cooling-off is over (`409 DEVICE_NOT_ALLOWED_YET`). The device comes from the token, or from `X-Device-Id` of a service that acts for the customer.
- A payment parked in repair keeps its reservation until an operator ends it.
- The process looks at the time every 5 seconds: 60 beats in five minutes, 1,440 in two hours, 17,280 in the longest wait of 24 hours. The beat is part of the process definition and is not a setting.

**Installing #716.** In this order:

1. `payments`, every replica. It answers the check before sending. On a filled table its new index (V59) locks writes to the limit reservations while it is built, so install in a quiet hour.
2. `payments-bff`, every replica. It passes on the device that confirms; an older `payment-process` ignores it.
3. `payment-process`: stop the old replicas before the new ones start, so that no old replica runs a step of the new definition. In the other order, with the cooling-off on, every confirmation is refused until `payments-bff` is updated.

A payment that was held or waiting before the update finishes on its earlier definition: five minutes to confirm, and no message that it waits.
- `payments` keeps the limit reservation on the order while it waits, however long that is, and gives it back at every end.
- `GET /process/v1/payments/held` lists every payment that waits, in `toConfirm`, and one not confirmed in time for `STEP_UP_NOT_CONFIRMED_LISTED_FOR` more.
- A message that cannot be sent is logged and never stops the payment.

**Installing #744.** In this order:

1. The bank profile with `ownBankCodes`, now required. `payments` and `payment-process` get it as `PAYMENTS_ON_US_BANK_CODES`.
2. `payments`, every replica (migration V61 and the read of the holder's name).
3. `payments-bff`, every replica. It passes on the new error codes.
4. `payment-process`. In front of an older `payments` it gets 404 for the name and answers `503 NAME_CHECK_UNAVAILABLE` to every payment by account number to this bank; nothing is sent.

Everything a start asks other services (both accounts, the payee's name, whether the payee is new, for PayNow also the number its name check was made for) is read before the database transaction opens, also for a later payment of a plan.


Deadline: the wait ends at `min(order validUntil, waitingSince + window)`; `validUntil` is read from the order when payments states one (D-083). Payments does not state one before the order is submitted today (tracked in a follow-up issue), so the configured window is the cap and the only limit until it does.

Guesses: after `STEP_UP_MAX_REFUSED` (default 3) tokens that iam refused for one order, the order is expired with reason `STEP_UP_ATTEMPTS_EXCEEDED` (payments has no state between `PENDING_AUTH` and `EXPIRED`) and the limit is released. The BFF also limits one customer to 5 tokens a minute (`429 STEP_UP_RATE_LIMITED`).

Payments wins: if `:expire` is refused because payments already expired the order, the process ends as expired; if payments already signed it, the process carries on to `:authorise`. Only any other state is parked in repair.

The token is never a process variable or job input. The route stores it in `prc_step_up_token` (short TTL, at most 30 minutes) and the process holds a reference; the sign step reads it, and `clear-token` deletes it after payments answered. The table holds the token in clear for that short time: restrict access to the schema and enable disk encryption at the database; application-level encryption of the row is a follow-up for the security review.

Timer cost: the wait uses a 5 s beat with a local check (no network call), so one pending order costs about 12 timer fires a minute; 1,000 pending orders are about 200 fires a second. It is replaced when the engine supports a timer duration taken from a variable or an expression (follow-up issue).

Known limits: the scam-hint input of `pay-step-up` has no source yet (no anti-scam stage), so it is launched neutral (`scamHint=NONE`). Payee newness (D-165): a payee is known when the payment names a `payeeId` whose customer record (`GET /api/v1/payees/{id}/facts`, #453) says a payment to it was already confirmed, and whose saved account and bank, or PayNow value, is the one this payment goes to (the value the name check was made for is read from `payments`). A payment without a `payeeId`, a scanned QR, and a payee that is new, unknown or not reachable launch with `payeeNew=true`; an own account, a biller and a later payment of a plan do not. So the process asks for step-up before payments' `:authorise` would refuse the unsigned order. Payments' own `signature-required-from` floor stays as a second check.

`GET /process/v1/payments/{paymentId}/creditor` (scope `svc:payment.creditor.read`, held by `payments-bff-svc` only) gives the payments-bff the stored creditor unmasked, so it can build the `creditorRef` of the step-up binding for an account at another bank. It is never passed to the app.

Demo: `STEP_UP_TIMEOUT=PT20S make demo`, then `STEP_UP_WAIT=60 tools/demo-step-up.sh` (S$1,000.00 confirmed with Face ID is sent; left unconfirmed for 20 s it expires). With the default five-minute window the script waits up to 330 s (`STEP_UP_WAIT`).

## New-device cooling-off (#302)

After a customer's device is bound, a payment to a new payee, or one that takes the total paid since the binding above the bank's total, is refused until the period ends. The refusal is `COOLING_OFF_ACTIVE` and the case read carries `opensAt`, the time payments open again. Own-account payments are exempt.

- The step `case.coolingOffFacts` reads the device from iam (`GET /api/v1/parties/{partyId}/devices/{deviceId}/facts`) and the customer's live cases since the binding from this service's own table, then rule set `pay-cooling-off` decides. The check runs after validation and before the limit is checked, so nothing is reserved.
- The device is named by the `device_id` claim of the exchanged start token (ADR-0011). A token with no claim, or a device iam does not know or has revoked, counts as bound now: the check fails closed. An iam that cannot answer fails the step.
- The period and the total are profile values (`newDevice.coolingOffHours`, `newDevice.maxTotalSgd`, with `features.coolingOff`), checked by `tools/apply-profile.sh --check` (12 hours is the regulatory floor). The rule set reads them as inputs, so no figure of the new-device rule is in a row.
- The profile drives the runtime: `tools/apply-profile.sh --emit-env [profile.yaml]` validates the profile and prints `NEW_DEVICE_COOLING_OFF_ENABLED`, `NEW_DEVICE_COOLING_OFF_HOURS` and `NEW_DEVICE_MAX_TOTAL_MINOR` (SGD `200.00` gives `20000`) for this service's environment. In the compose demo: `tools/apply-profile.sh --emit-env profiles/bank-a/profile.yaml > deploy/.env`, which compose reads and passes to `payment-process` (defaults without it: `false`, 12, 20000). Do this only for a demo that has the device claim; the demo stack is otherwise left off. `tools/test-apply-profile-env.sh` (run by `tools/ci-local.sh`, job `profile`) proves a 24 hour profile gives 24 hours, `docker compose config` resolves `NEW_DEVICE_COOLING_OFF_HOURS=24` for `payment-process`, and a period under 12 hours is refused.
- **Keep the flag OFF outside the demo.** `NEW_DEVICE_COOLING_OFF_ENABLED=false` is the default, and the value printed by `--emit-env` must not be applied to a real bank until three things ship: (a) the Keycloak `device_id` mapper on the exchanged token, with an exchanged-token test and a per-tenant, per-party device ownership check in iam (Phát and Tín); (b) cooling-off checks for adding a payee, raising limits and disabling alerts (D-104).
- `SCREENING_OWN_ACCOUNT_PAYMENT_TYPES` (default `OWN_TRANSFER,INTERNAL_TRANSFER`): payment types that may be exempt.
- `SCREENING_OWN_ACCOUNT_PRODUCTS` (default `EVERYDAY,SAVINGS`): product codes whose own-account moves are exempt from name screening (D-110). The exemption also needs both accounts active and unrestricted, one OWNER with a SINGLE mandate on each, the customer active and unrestricted, and no other-bank code; otherwise the creditor is screened. Empty turns the exemption off.
- If the flag is on and the realm has no mapper, the check fails closed: the token has no `device_id`, so the device counts as bound now and the customer is held in cooling-off for the whole period. Nothing is paid by mistake, but every payment to a new payee or above the total is refused, and **no payment at all can be confirmed** (`409 DEVICE_NOT_ALLOWED_YET`, #716): two devices without a name do not count as the same one. So the flag stays off until the token carries the claim.

## Scam scoring and the call-back hold (#304)

After the limit is reserved, the stage `scam.facts` reads the device age (iam), the customer's payments of the last 24 hours (this service's table) and the fraud adapter's payee assessment (`POST /fraud/v1/payee-risk-assessments`). Rule set `pay-scam-signals` (hit policy `collect`) adds points per signal: new payee 30, device bound under 7 days 30, velocity from 5 payments 20 and from 10 another 20, payee risk from 50 20 and from 80 another 20, mule listed 100. Rule set `pay-scam-outcome` turns the points into `ALLOW`, `WARN` or `HOLD` with two cut-offs read from the profile (`scam.warnScore` 40, `scam.holdScore` 70; first cut-offs, tuned before any bank pilot). Own-account payments score nothing. An adapter that cannot answer fails the step, which the engine retries, so no payment goes on unscored. The payee is sent by its kind (#717): an account as `ACCOUNT`, a PayNow or QR payee as `MOBILE`, `NRIC` or `UEN` with the value read from `payments` (`GET /api/v1/proxy-lookups/{id}/payee`, so install `payments` first), a bill as `BILLER`, an overseas beneficiary as `OVERSEAS`; a bank's own fraud adapter must accept all of them. A proxy or biller value over 64 characters is refused, not cut; an overseas beneficiary name is still cut to 64, on purpose.

- `WARN` only raises the scam hint of `pay-step-up`, so the customer is asked to confirm again.
- `HOLD` opens a call-back hold at payments (`POST /api/v1/callback-holds`), which keeps the limit reservation. The process then checks the hold every five seconds: `RELEASED` (an operator let it go, D-101) carries on to step-up and sending; `CANCELLED` or `EXPIRED` (payments has already released the reservation) rejects the order with `HOLD_CANCELLED`.
- The case read shows `hold.callBackBy` and `hold.holdExpiresAt` while the payment is held, and nothing else: no score, signal or reason (D-105). `callBackBy` counts `scamHold.callBackHours` of call time (08:00 to 21:00 Singapore); a hold at 8:42 pm is called by 11:42 am the next day. `holdExpiresAt` is `scamHold.expiryHours` of plain clock time after the hold.
- `GET /process/v1/payments/held` (`svc:payment.read`) lists the customer's own PENDING payments whose hold is `HELD`, newest first, at most 20, for the Home banner and the Activity row. The customer and tenant come from the token; another customer's payment is never listed. Each item carries the two times and nothing about why.
- The hold's state is kept in `prc_callback_hold` (read model; payments owns the hold, its score and its audit trail).
- Profile: `features.scamSignals`, `scam.*` and `scamHold.*`; `tools/apply-profile.sh --emit-env` prints the `SCAM_*` variables below. Off by default.

<a id="sanctions-screening-305"></a>

## The check before a payment is sent (#305)
- After the cooling-off check and before the repeat warning, `case.screen` asks the screening port (`SCREENING_URL`) about the creditor and rule set `pay-screening` reads the answer. `CLEAR` carries on. A payment held for a check (`:hold-for-review`) stays `PENDING` and waits (next section); nothing is reserved or sent. A refused payment (`:block`) ends `REJECTED` with `PAYMENT_BLOCKED`. A screening that cannot answer rejects the order (`SCREENING_UNAVAILABLE`): the stage fails closed.
- A PayNow proxy or SGQR payment (a QR resolves to a proxy, so both share this path) carries no creditor name from the channel, which holds only the masked one. `case.screen` reads the registered name the hub returned at lookup from `payments` (`GET /api/v1/proxy-lookups/{lookupId}/registered-name`, service scope, tenant from the token) and screens that name; the customer is still shown only the masked name, and the name is never logged. A lookup with no registered name is answered `NAME_UNAVAILABLE`: nothing is asked of the screening and rule `SCR-NAME-UNAVAILABLE` rejects the order with `SCREENING_NAME_UNAVAILABLE` (the customer still sees the generic declined text); a lookup that cannot be read is `ERROR` and fails closed as `SCREENING_UNAVAILABLE`. The lookup must be the order's own: same tenant, same customer (`partyId`), `CONFIRMED` and not past `expiresAt`; any other lookup is `ERROR` and nothing is screened. An order that is both overseas and proxy is ambiguous: nothing is screened and it is `ERROR` (rejected), because neither the client `creditorName` nor the lookup name may stand for the other.
- The kill switch, the account freeze and operator blocks are checked by `payments` when the order is created; a refusal ends the case `REJECTED` with the code `PAYMENT_TYPE_SUSPENDED`, `DIGITAL_PAYMENTS_FROZEN` or `PAYMENT_BLOCKED`.

## A payment held for a check (#674, D-146, D-147)

- **The wait.** The case waits for `payments.order.screened.v2` or `payments.order.blocked.v2`, or for a one-minute beat, and then reads the order. The state of the order decides, so a missed event costs at most a minute. The process does not know who decided and never lets an order go itself.
- **Let go (`VALIDATED`).** The checks that still apply run again: the stops of the bank (payment type, customer freeze, operator block), the PayNow name check, the customer, the accounts and the new-device cooling-off. Then the payment goes on at the repeat warning, reserves the limit and is sent once. If it needs a confirmation, the customer gets the standard request and the time starts then.
- **Refused (`BLOCKED`).** The case ends `REJECTED` with `PAYMENT_BLOCKED` and the general text.
- **No decision.** payments fixes when the hold ends and returns it as `holdEndsAt` on the order read (`heldPayment.expiryHours` of the bank profile, set on payments only). After it the process asks payments to end the order with `onlyIfHeld`. A `409` means that a decision came first or that payments' clock has not reached the end: the order is read again on the next beat. If payments gives no end, the case waits for a decision and logs a warning.
- **A PayNow name check that has ended (#701, D-156).** payments looks the payee up again just before it sends a payment that was let go, so the old end neither refuses the payment nor shortens the time to confirm. `NameCheckValidity` reads `renewable` from `GET /api/v1/proxy-lookups/{lookupId}`: `true` means no end, `false` refuses before the customer is asked to confirm, and without it the end of the check applies. When payments finds another payee, or gets no answer, the case ends with `PROXY_LOOKUP_EXPIRED`, nothing is sent and the customer starts a new payment. A scanned QR and an overseas payment keep the end of their check.
- **Known limit: payments started before this version.** A running instance keeps the process version it started with, so this covers every payment started before the update, for example a scheduled one that is held weeks later, not only those already held. Once held, its instance ends and nothing picks it up. Such a payment may only be refused, never let go: nothing would send it. payments knows them: only the current definition sends `waitsForDecision` when it holds the order (input of `hold-screening`), and a release without it answers `409 HELD_PAYMENT_RELEASE_NOT_ALLOWED`. Find them with `SELECT payment_id FROM pay_order WHERE status = 'PENDING_REVIEW'` in the payments database, compared with the running instances in the cockpit, and have two people refuse each one through `/api/v1/held-payment-decisions` (`REFUSE`) before its hold ends. From the end on nothing can be decided, and `:block` closes it. The customer's case is not closed by this and still reads `PENDING`. A demo stack is reset instead.

## Rule decisions for the trace (#329)

Every rule decision of a payment (eligibility, account and payee checks, duplicate, cooling-off, screening, scam signals and outcome, limits, step-up,
notification) is queued in `prc_rule_decision_outbox` in the transaction of the step that took it, with the rule set, its version, the rule that
matched and the answer. A relay posts each one after commit to `POST /api/v1/payment-orders/{paymentId}/rule-decisions` of `payments` with the
service token (`svc:payments.write`); the `Idempotency-Key` and the `decisionKey` are `<STAGE>:<decision id>`, so a replay changes nothing. No HTTP call
runs inside a transaction. A failure waits longer each time (5 s doubling to 10 min) and is dead-lettered after 8 attempts (`status = 'DEAD'`; payments
refusing a decision for good, any 4xx but 401, 403, 404, 408, 409, 425 and 429, dead-letters it at once; 401 and 403, a token or scope problem, wait and retry like an outage). A payment never waits for its trace.
Settings are `payment-process.rule-decisions.*` (env `RULE_DECISIONS_RELAY_ENABLED`, `RULE_DECISIONS_SWEEP_INTERVAL`, `RULE_DECISIONS_BATCH_SIZE`,
`RULE_DECISIONS_LEASE`, `RULE_DECISIONS_LEASE_MARGIN`, `RULE_DECISIONS_MAX_ATTEMPTS`, `RULE_DECISIONS_INITIAL_BACKOFF`, `RULE_DECISIONS_MAX_BACKOFF`). The lease is left unset by
default and is then `batch-size` x (connect + read timeout) + `RULE_DECISIONS_LEASE_MARGIN` (30 s), so a slow payments never lets a second replica take a row
still waiting its turn; a lease set shorter than that stops the service at startup. Dead rows raise the gauge `payment.rule_decisions.dead{tenant}`; alert
when it is above zero. List them with `SELECT * FROM prc_rule_decision_outbox WHERE tenant_id = :tenant AND status = 'DEAD'`; after a fix run
`UPDATE prc_rule_decision_outbox SET status = 'PENDING', attempts = 0, next_attempt_at = now() WHERE tenant_id = :tenant AND status = 'DEAD'`
(`last_error` stays for diagnosis).

## Run locally

`make demo` from the repository root. Cockpit: http://localhost:8081/bpm/cockpit, users `ops` (read), `maker` (drafts a rule change) and `checker` (approves it), password from `HORUS_DEMO_PASSWORD` (dev profile only).

## Environment

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | 8081 | HTTP port |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local payment_process database | PostgreSQL connection |
| `OIDC_ISSUER`, `OIDC_JWKS_URI` | empty | Keycloak realm `horus-bank`; the service refuses to start without a JWKS address |
| `PROCESS_CREDITOR_KEYS_FILE` | none | path of a file the secret store mounts (a Kubernetes Secret volume), in properties form: `active.<tenant>=<kid>` and `key.<tenant>.<kid>=<base64, 32 bytes or more>`. The keys bind an overseas creditor to the customer's step-up (ADR-0014). Per tenant and versioned: keep a retired key for at least the longest `PENDING_AUTH` life plus the step-up token life. The file is read again when it changes, so a rotation needs no restart. payments holds the same file (`PAYMENTS_CREDITOR_KEYS_FILE`); the BFF never does. With no file, overseas payments answer 503. Never put a key in configuration, compose or an image |
| `PAYMENTS_ON_US_BANK_CODES` | HORUSSGSG | this bank's own codes, comma-separated: the holder's name of such an account comes from the bank's own name check, never from the request (#744). `payments` reads the same setting and must get the same value; take it from `ownBankCodes` of the bank profile (`tools/apply-profile.sh --emit-env`) |
| `PROCESS_BILL_REFERENCE_KEY` | none, required | secret of at least 32 characters. The customer's bill reference (it can be a card number) is sealed with AES-256-GCM in `prc_payment_case.attrs` and deleted when the case ends; the process variables and logs never hold it. Changing the key makes the reference of a case still open unreadable |
| `PAYMENTS_URL` | localhost:8082 | the payments service. The process makes no hold or posting call. Account facts and the own-account check are read from `payments` (`GET /api/v1/accounts/{id}/facts`), which reads the bank's core through `core-acl` (D-080) |
| `KAFKA_BOOTSTRAP`, `ORDER_EVENTS_CONSUMER_ENABLED`, `PAYMENTS_EVENTS_TOPIC` | localhost:9092, false, `payments.events.v1` | the order events that end the hub wait |
| `OCCURRENCE_EVENTS_GROUP_ID`, `OCCURRENCE_LIMIT_CHANNEL` | `payment-process-occurrences`, empty | scheduled and repeating payments (#311, #312): the consumer group that starts a repeating payment's occurrences, and the channel (`MOBILE` or `WEB`) whose bank cap applies to a payment no customer is making; empty applies the strictest cap. They need `ORDER_EVENTS_CONSUMER_ENABLED=true`. |
| `ALERT_EVENTS_GROUP_ID`, `payment-process.alert-notify.kinds.<KIND>.{enabled,channel,template,text}` | `payment-process-alerts`, see `application.yml` | the alerts payments raises (`payments.alert.raised.v1`) that need a message, all except `PLAN_PAYMENT_FAILED`. `text` is required for a kind that is sent and is all the customer gets outside the app (D-162). The consumer sends each one once (marker table `prc_alert_notice`, keyed by tenant and event id; tenant from the event) through customer to the notification adapter, with the text, channel and template set per kind. A kind not listed or `enabled: false` is not sent; the service does not start when `PLAN_STOPPED`, `PLAN_PAYMENT_SKIPPED` or `SCHEDULED_PAYMENT_CANCELLED` is switched off (D-122). A send that fails on an outage, 5xx or timeout is retried on `retry-backoffs`; a bad event (malformed, tenant not `[A-Za-z0-9_-]{1,64}`, a missing field, a 4xx refusal) or exhausted retries is parked in `prc_alert_dead_letter` (reason, no payload) and counted in `payment.alert_notify.dead{reason}`; retries in `payment.alert_notify.retry`. Retention of `prc_alert_notice` and `prc_alert_dead_letter` is a follow-up (purge job). Needs `ORDER_EVENTS_CONSUMER_ENABLED=true`. |
| `OCCURRENCE_CLAIM_LEASE`, `OCCURRENCE_SWEEP_INTERVAL` | `2m`, `1m` | recovery of a repeat's occurrence whose start died after it was claimed: a claim with no payment older than the lease is taken over by the sweep (or the next delivery); the payment id of an occurrence is fixed, so a second start finds the first case. One sweep takes batch after batch while payments start |
| `HUB_STATUS_TIMEOUT`, `HUB_MAX_QUERIES`, `HUB_PENDING_DEADLINE` | PT20S, 3, PT30M | the hub wait: when to start querying (at most PT10M; keep it above 18 s, the longest time `payments` may take to check a payee again before it sends), how many queries before UNKNOWN (at most 10), how long a PDNG order may wait (at most PT24H). A value out of bounds stops the service at startup |
| `HUB_TICK`, `HUB_PENDING_TICK` | PT10S, PT1M | how often a waiting order is read (also the spacing of the status queries), and how often while the hub reports it pending. Each at most PT5M, and the tick at most the status timeout. A tick below 5 s, or a pending tick below 1 minute, is rounded up to the engine beat. Per bank: `payment-process.hub-wait.tenants.<tenantId>.<setting>` overrides any hub wait setting. Load: design section 9.1 |
| `HORUS_SERVICE_TOKEN_CONNECT_TIMEOUT`, `HORUS_SERVICE_TOKEN_READ_TIMEOUT` | PT1S, PT3S | how long to wait for the token endpoint. After a failure the service does not ask again for 2 seconds; a token that is still valid stays in use |
| `SERVICE_TOKEN_URI`, `SERVICES_CLIENT_ID`, `SERVICES_CLIENT_SECRET` | empty, `payment-process-svc`, empty | client-credentials sign-in for the engine steps; the client holds `svc:payments.*` and `svc:on-behalf` |
| `OIDC_AUDIENCE`, `OIDC_ALLOWED_CLIENTS` | `payment-process`, `payments-bff-svc` | the audience and calling clients (`azp`) this service accepts; a customer token has neither, so `/process/**` and `/api/bpm/**` refuse it |
| `SCAM_ENABLED`, `SCAM_WARN_SCORE`, `SCAM_HOLD_SCORE`, `SCAM_VELOCITY_WINDOW_HOURS`, `SCAM_CALL_BACK_HOURS`, `SCAM_EXPIRY_HOURS`, `SCAM_CALL_OPENS`, `SCAM_CALL_CLOSES`, `SCAM_CALL_ZONE`, `SCAM_FRAUD_URL` | `false`, 40, 70, 24, 4, 24, `08:00`, `21:00`, `Asia/Singapore`, `http://localhost:9093` | Scam scoring and the call-back hold (#304), mirroring `features.scamSignals`, `scam.*` and `scamHold.*` of the bank profile |
| `NEW_DEVICE_COOLING_OFF_ENABLED`, `NEW_DEVICE_COOLING_OFF_HOURS`, `NEW_DEVICE_MAX_TOTAL_MINOR`, `NEW_DEVICE_CURRENCY`, `NEW_DEVICE_CLAIM`, `IAM_URL` | `false`, 12 (not below 12), 20000, `SGD`, `device_id`, `http://localhost:8087` | New-device cooling-off (#302), mirroring `features.coolingOff` and `newDevice.*` of the bank profile |
| `START_TOKEN_ALLOWED_AZP`, `START_TOKEN_MAX_LIFETIME`, `START_TOKEN_RETENTION_SKEW` | `payments-bff-svc`, PT120S, PT120S (retention skew, at least 120 s) | `POST /process/v1/payments` takes only a token the payments BFF exchanged for the customer's (ADR-0011): customer and tenant from its claims, a single-use `jti`, lifetime (`exp - iat`) at most the ceiling. `X-Customer-Id` and `X-Tenant-Id` are not read and a disagreeing value is refused. Refusals are audited in `prc_start_token_refusal` |
| `STEP_UP_MAX_REFUSED` | 3 | refused tokens one order accepts before it expires |
| `STEP_UP_TIMEOUT`, `STEP_UP_TOKEN_PREFIX` | PT5M, `sut_` | how long the customer has to confirm with step-up before the order expires (at most PT30M; checked on the engine's 5 s beat, so rounded up to the next beat; per bank `payment-process.step-up.tenants.<tenantId>`), and the prefix of an iam step-up token |
| `STEP_UP_AFTER_RELEASE_TIMEOUT` | PT2H | how long the customer has when the bank let the payment go on, PT5M to PT24H, checked at start (`releasedPayment.confirmMinutes` of the bank profile; per bank `payment-process.step-up.after-release.tenants.<tenantId>`) |
| `STEP_UP_NOT_CONFIRMED_LISTED_FOR` | PT24H | how long a payment not confirmed in time stays in the customer's list, PT5M to P7D (`releasedPayment.notConfirmedListedHours`) |
| `STEP_UP_SEND_MARGIN` | PT5S | time kept to send the payment before its rate ends, at most PT1M |
| `STEP_UP_WAITING_CHANNEL`, `STEP_UP_NOT_CONFIRMED_CHANNEL` | PUSH | how the two messages are sent: PUSH, EMAIL, SMS or PUSH_AND_EMAIL |
| `OVERSEAS_LIMIT_CURRENCY`, `OVERSEAS_LIMIT_PAYNOW_DAILY_MINOR`, `OVERSEAS_LIMIT_SWIFT_DAILY_MINOR` | `SGD`, 100000, 5000000 | the customer's daily totals for `SG_XB_PAYNOW` (S$1,000.00) and `SG_SWIFT_OUT` (S$50,000.00), minor units; demo values until the bank sets its own. They bind to `payment-process.limits.overseas.{currency,paynow-cross-border-daily-minor,swift-out-daily-minor}`, each `@Min(1)`, currency three capitals. A tenant overrides any of them under `payment-process.limits.overseas.tenants.<tenantId>.{currency,paynow-cross-border-daily-minor,swift-out-daily-minor}`; a figure the tenant leaves out keeps the bank's default. **Currency rule:** one currency applies to both totals of a tenant, and the totals are never converted. A tenant that sets only `currency` keeps the default minor amounts in the new currency (SGD 1,000.00 becomes USD 1,000.00), so set the amounts together with the currency. A payment in another currency than the total's is refused by the limit check, not converted. |
| `LIMIT_ZONE` | `Asia/Singapore` | time zone in which a day ends; a declined payment reports the next midnight there as `limit.resetsAt` |
| `SPRING_PROFILES_ACTIVE` | none | `dev` activates the cockpit operator, the development tenant `bank-a` and the seeding of `pay-limits` through maker-checker |
| `HORUS_DEMO_PASSWORD` | empty | password of the demo cockpit operator (dev only) |
| `SESSION_COOKIE_SECURE` | true | set false for the plain-http laptop demo |
| `COCKPIT_ENVIRONMENT` | demo | label shown in the cockpit |

The daily limit (S$3,000.00 for an internal transfer) lives in `src/main/resources/rules/pay-limits.yaml`; change it through the rule engine, not in code.

## Scheduled and repeating payments (#311, #312)

`requestedExecutionDate` (and `schedule.recurrence`) on `POST /process/v1/payments` hold the payment for a later day. Payments keeps the order `SCHEDULED`; the case waits for `payments.order.activated.v2` or `payments.order.cancelled.v2`. On the day the process reads the order again and joins the standard flow at eligibility, so limits, screening and the other checks run again with that day's rules; a payment the bank would refuse today is refused, with the usual reason. A cancel ends the case `REJECTED` with `SCHEDULE_CANCELLED`. Each later payment of a repeat is its own case, started when payments publishes `payments.standing-instruction.occurrence-due.v1` (marker table `prc_occurrence_start`, so a second delivery starts nothing). A payee behind a PayNow proxy is not repeated. A bill plan's reference is read from payments on the day and never travels in the event. A plan stopped between the announcement and the start is reported to payments (`:miss`, reason `PLAN_STOPPED`) so the customer is told; the last occurrence of a plan that just turned COMPLETED is still paid.

The step-up and new-device rules run once, when the payment is made (D-122, #740). A payment for a later date that the new-device rule refuses ends `REJECTED` at once with `COOLING_OFF_ACTIVE`; on the day the device is not asked for again. `pay-approve-ahead-v1` asks for the code at once, and an answer that does not come inside the step-up window ends the case `REJECTED` with `STEP_UP_EXPIRED`. The approval stays on the order in payments. On the day `pay-step-up` asks nothing more (row `SU-DECIDED-WHEN-MADE`), also after a hold that was let go; limits, screening, scam checks and holds still run. A payment the customer confirmed goes through `check-before-sending` (`ahead.confirmed`, or an amount raised while it waited): a switch, freeze or block set meanwhile ends it `REJECTED`, and the customer is told without the reason. One that needed no code is not checked against them (#653). The day or a cancel can come while the device is read or the code is asked for, and its event is then lost, so the process reads the order (`read-after-ahead`) before it waits. If the day comes before the customer could be asked, the payment is asked for on the day, like one made now. `scheduledFor` shows once nothing is left to confirm.

The customer can change the amount of a plan while its first payment waits (#740). On the day `refresh-order` reads the order again, every later step takes the amount from it (`order.amount`, `order.amountMinor`), and the case is set to it.

Nobody is signed in when a later payment starts (#732). For the one call that starts the process, the service acts for the tenant and the customer of the stored case with the role `ROLE_PAYMENT_PLAN_START` (`processes:start` only). The date comes from the plan (`lastDue` of payments, asked for by the number of the payment), and the case and its process are stored in one transaction, so a start that fails leaves nothing behind.

| A later payment that does not start | What happens |
|---|---|
| Payments, the engine or the database is away | The sweep tries again. The gauge `payment.plan_occurrences.unstarted{tenant}` counts it; every copy of the service reports the same count, so alert on the maximum, not the sum, when it stays above zero for ten minutes. |
| The bank refuses it for good (`ACCOUNT_NOT_OWNED`, `PAYMENT_TYPE_INACTIVE` and so on), the plan was stopped, or the payee cannot repeat | Reported once to payments (`:miss` with the code) and not tried again. |
| The customer never confirmed the plan and a confirmation was needed | The same, with `APPROVAL_MISSING`. If payments finds it only when the order is made, or the date is not the plan's (`OCCURRENCE_MISMATCH`), the case ends `REJECTED` and the customer is told. |
| It is past the catch-up days of payments | The same, with `START_PAST_CATCH_UP`. |
| Payments has it stored as missed, also when that happens after its process started | It is not made. Payments refuses the order with `OCCURRENCE_REPORTED_MISSED` and the case ends `REJECTED`. |

Every payment that was announced can still be made inside the catch-up days, also when the customer skipped the next one since, or when a weekend put several payments of a daily plan on one Monday. Each is made once.

A reported payment writes an audit row on the plan and `payments.standing-instruction.occurrence-missed.v1`, and counts in `payment.plan_occurrences.missed{reason}`; alert on any increase. Install `payments` 0.47.0 before this version: an older one does not name the date of every payment, so later payments wait and are tried again, and it cannot ask for the code before the day.

## Sample

`$TOKEN` is a token exchanged for the customer's (see `tools/demo-m0.sh`, function `exchanged`): audience `payment-process`, scope `svc:payment.start`, valid 60 seconds, usable once.

```bash
curl -s -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: k1' -H 'Content-Type: application/json' \
  -d '{"paymentType":"INTERNAL_TRANSFER","debtorAccountId":"acc_...","creditorAccountId":"acc_...","instructedAmount":{"currency":"SGD","amountMinor":10000}}' \
  localhost:8081/process/v1/payments        # 202, replay 200 with Idempotency-Replayed: true

# Satish pays S$120.00 to an account at DBS
curl -s -H "Authorization: Bearer $TOKEN" -H 'Idempotency-Key: k2' -H 'Content-Type: application/json' \
  -d '{"paymentType":"SG_FAST_ACCOUNT","debtorAccountId":"acc_...","creditorAccount":{"accountNumber":"0123456789","bankCode":"DBSSSGSG","name":"Lim Mei Ling"},"instructedAmount":{"currency":"SGD","amountMinor":12000}}' \
  localhost:8081/process/v1/payments        # 202; GET the case until COMPLETED, or REJECTED with the hub's reason code
```

## Step error codes

A remote step that cannot finish returns a failure with one of these codes. The engine retries only the retryable one.

| Code | Retryable | Meaning |
|---|---|---|
| `DOWNSTREAM_UNAVAILABLE` | yes | The downstream service did not answer. |
| `DOWNSTREAM_REJECTED` | no | The downstream service answered with an error status. |
| `STEP_ERROR` | no | The step raised an unexpected error; the detail is the exception class only. |
| `TENANT_MISMATCH` | no | The tenant of the step cannot be trusted: a `tenantId` process variable disagrees with the token tenant (case counts), or the token has no tenant. No downstream call is made. The log and the detail hold no tenant value and no payment data. |

The tenant of every step is the token's. Only `TenantGuard` reads the `tenantId` variable, and an architecture test keeps it so. Local steps raise the same refusal as an exception that fails the instance.

### Overseas screening (M6)

The beneficiary and every identifier of the bank that is present (name, BIC, clearing code such as ABA or IFSC) are separate screening subjects, each with its own key (`screen:<paymentId>`, `screen:<paymentId>:bank:<field>`). A subject that fails is asked once more. A `TRUE_HIT` on any subject blocks. If any subject still could not be screened, the answer is `NOT_SCREENED` (rule `SCR-NOT-SCREENED`, reject, reason `SCREENING_UNAVAILABLE`), even if another subject was a `POSSIBLE_HIT`, so a compliance review of the bank cannot release a payment whose beneficiary was never screened. The step output `screening.screeningRefs` keeps the reference of every check for audit.

## Creditor-binding keys: mount and rotation (#338, ADR-0014)

`payments` and `payment-process` read the same properties file (`PAYMENTS_CREDITOR_KEYS_FILE`, `PROCESS_CREDITOR_KEYS_FILE`). The BFF never does.

- **Compose (dev and demo only).** `make demo` runs `tools/gen-dev-creditor-keys.sh`, which writes `deploy/compose/keys/creditor-keys.properties` (git-ignored, labelled as dev keys) and compose mounts the directory read-only at `/run/horus/keys` in both services. `tools/gen-dev-creditor-keys.sh --rotate` adds a key version. These keys are not for any bank environment.
- **Kubernetes.** Create one Secret per environment from the bank's secret store, never from a file in this repository: `kubectl create secret generic creditor-binding-keys --from-file=creditor-keys.properties=<file>`. Mount it read-only at `/run/horus/keys` in both pods (volume `secret.secretName`, `defaultMode: 0440`, `fsGroup` of the service user), set the file variable to `/run/horus/keys/creditor-keys.properties`, and mount the directory, not a `subPath`: a `subPath` mount never sees an update. No key material goes in chart values; values name only the Secret. Only the `payments` and `payment-process` service accounts may read it. This repository holds no Helm chart for either service yet, so the chart change waits for the chart.
- **Rotation.**
  1. Add the new version to the secret store: a new `key.<tenant>.<kid>` line and `active.<tenant>=<newKid>`. Keep every earlier `key.` line.
  2. Update the Secret. Both services read the file again on change, so no restart is needed. A Kubernetes Secret volume updates within about a minute.
  3. Check that the file changed in both pods: `kubectl exec <pod> -- ls -l --time-style=full-iso /run/horus/keys/` shows a new modification time. The services reload on modification time only (security finding F1), so a rewrite that keeps the same time is missed; if in doubt, change the file twice at least one second apart or restart the pods.
  4. Check that a new overseas order carries the new kid in its digest (`OVERSEAS1:<kid>:...`; read it in a test tenant, never log it).
  5. Retire the old key only when no order in `PENDING_AUTH` holds its kid, and not before the longest `PENDING_AUTH` life plus the step-up token life has passed. Then remove its `key.` line the same way. A key removed early makes those orders answer 503 at sign.
- **Deploy order.** `payments` 0.24.0 and `payment-process` 0.12.0 roll out together.
