# ADR-0014: The customer's step-up for an overseas payment is bound to a keyed digest of the creditor

- Status: Proposed (backend, 2026-12-22), for security review (An) and architecture review (Kiến). Written for the prerequisite of #338.
- Date: 2026-12-22
- Deciders: security (reviews), architecture (merges), product owner (accepts the residual risk below)
- Scope: `libs/horus-commons/common-binding`, `process/payment-process` (`OverseasCreditor`, `CreditorBinder`, the creditor read), `services/payments` (`OverseasOrders`, `SignBinding`, migration V48), `experience/payments-bff` (relays; follows in its own PR)
- Related: ADR-0010 (customer step-up behind a port), ADR-0011 (token exchange), D-132 (firm quotes), issue #338 (M6 app), review of An on #338 (R1 to R5)

## Context

A step-up proves the customer confirmed one payment: iam binds the token to `paymentId`, `debtorAccountId`, `creditorRef`, `currency` and `amountMinor`, and `payments` rebuilds those facts from the stored order when it signs (ADR-0010). For a domestic payment `creditorRef` is the account number. For a beneficiary abroad that would put the IBAN, the account number or the proxy value in the BFF, in iam, in the process case row and in logs. It must not. The customer sees only a masked view (first letter of each name word, last four of the account, the bank, the country and the amount the beneficiary receives). Something else has to bind the confirmation to the real beneficiary.

A plain SHA-256 of the creditor is not enough. An account number has 8 to 17 digits and an IBAN has a fixed bank and branch prefix, so anyone who holds the hash (a device log, a support screenshot, a copy of the iam or process database) and knows the country, bank, quote and amount can enumerate the account. The same hash on two orders would also show that they share a beneficiary.

## Decision

1. **Reference.** `creditorRef = "OVERSEAS1:" + kid + ":" + lowercase hex HMAC-SHA256(key[tenant, kid], bindingBytes)`. The key is per tenant and versioned by `kid`. It lives in the secret store, is mounted as a file (`PROCESS_CREDITOR_KEYS_FILE`, `PAYMENTS_CREDITOR_KEYS_FILE`), and is readable only by the `payment-process` and `payments` service accounts. The BFF never holds it. The prefix versions the grammar; a parser refuses any prefix it does not know.
2. **Binding bytes, version 1.** UTF-8 of `HORUS-OVERSEAS-CREDITOR-V1` LF, then `S<n>:<tenantId>` LF, `S<n>:<paymentId>` LF, `S<n>:<paymentType>` LF, then the creditor map. `n` is the number of UTF-8 bytes that follow. A map is `{`, its entries sorted by the UTF-8 bytes of the key, `}`; an entry is `<n>:<key>=<value>;` (`n` the byte length of the key); a value is a scalar `S<n>:<text>` or a map. Nothing else: no null, no list, no number (`creditAmount.amountMinor` is base-10 text, no sign, no leading zero). An absent field is omitted and there is no empty map. The fields are fixed (country, beneficiary with name, accountNumber, iban, address and proxy parts, bank with name, bic, localClearingCode, quoteId, creditAmount currency and amountMinor, chargeBearer, purposeCode); any other field is refused by both services, never ignored. The tenant and payment id make the same beneficiary give a different digest on every order, so no digest correlates two orders, and a digest copied from another order is useless. The payment type picks the rail, so it is bound.
3. **Hash what is paid.** `payment-process` normalises once, at accept: well-formed UTF-16 (a lone surrogate is refused), NFC, the spaces at both ends removed, interior spaces kept as typed, and a text refused when it holds a control, format (`Cf`: zero-width, bidirectional embeddings, overrides and isolates, byte order mark), line or paragraph separator, any space other than U+0020, surrogate or unassigned character. That form is what is stored, what goes to payments and the hub, and what is hashed. `payments` never re-normalises: it takes the received creditor, requires it to be in that form, and hashes it.
4. **Two makers, one answer.** `payment-process` makes the digest at accept, stores it with the case and sends it to `payments` in `creditor.creditorRef`. `payments` makes it again from the bytes it received, with the key id in the reference, and refuses the order with `422 CREDITOR_BINDING_MISMATCH` if it differs (one message, no field named; a counter `payments.overseas.binding.mismatch` is alerted on a non-zero rate because it means the modules have drifted). It stores its own value on the order. At sign it uses the stored value: nothing the sign call carries can change it. An unknown or purged `kid`, or an order with no digest, is `503 STEP_UP_UNAVAILABLE` at sign and `503` at accept; there is never a fallback to a plain binding.
5. **Never returned to the app.** The digest is on the process creditor read (service to service, for the BFF only), together with the masked view, in one read of the case, so the view the customer confirms and the binding sent to iam are one snapshot. It is on no case read, no payments reply, no event, no log and no metric label. iam gets it only as the `creditorRef` fact; iam's `display` carries masked fields only.
6. **Fixed after the digest.** From the moment the order holds its digest, no path changes the beneficiary, bank, quote, amount, debit account or type: the services have none, and a trigger on `pay_order` (V48) refuses it (only the sealed copies may be dropped when the order ends). A quote is taken once under a row lock; a trigger on `pay_fx_quote` refuses any change to a bound quote and its deletion. The rate, fee and total are not in the digest, so `payments` locks them at accept and does not read the quote at sign: an order whose quote has lapsed while the customer confirmed still signs at the accepted rate, and the quote expiry is enforced before the hub submission (D-132).
7. **Rotation.** `payment-process` binds new orders with the tenant's active `kid` and sends it inside the reference. A retired key stays in the file for at least the longest `PENDING_AUTH` life plus the step-up token life. The file is read again when it changes.

```mermaid
sequenceDiagram
    participant PP as payment-process
    participant PAY as payments
    participant BFF as payments-bff
    participant IAM as iam
    PP->>PP: normalise once, HMAC with key[tenant, active kid]
    PP->>PAY: create order (creditor as stored + creditorRef)
    PAY->>PAY: HMAC again from the bytes received, same kid
    alt differs or kid unknown
        PAY-->>PP: 422 CREDITOR_BINDING_MISMATCH or 503
    else same
        PAY->>PAY: store creditorRef (order and quote now fixed)
    end
    BFF->>PP: creditor read (one snapshot: masked view + creditorRef)
    BFF->>IAM: challenge, creditorRef fact; display masked only
    PAY->>IAM: consume, creditorRef from the stored order
    IAM-->>PAY: refused if the facts differ
```

## Consequences

- No beneficiary account, IBAN, proxy value or name is read, held or logged by the BFF; a dump of iam or the process database does not give an attacker a way to enumerate the account.
- Two services carry the grammar through one library (`common-binding`). Three golden vectors, the same bytes in the library, `payment-process` and `payments`, with a test that fails when the copies differ, stop silent drift. The test keys in the fixture are marked TEST KEYS ONLY.
- A key outage stops overseas orders and overseas signing (503), not other payment types.
- The idempotency fingerprint of the start call is already an HMAC under a key derived from the service secret (`AesGcmBillReferenceCipher.fingerprint`), so the stored fingerprint is not a plain hash of the beneficiary.

## Residual risk (for the product owner to accept in writing before the M6 demo)

The customer confirms a masked view. A device with malware can place an order whose masked view looks right but whose beneficiary is a mule, because the malware controls what is typed. The step-up proves the customer confirmed what the BFF showed, not that the beneficiary is the one meant. Showing the bank and the credit amount reduces this. Screening and the name check at accept stay the main controls. Recorded in `docs/THREAT-MODEL.md` as R-04.
