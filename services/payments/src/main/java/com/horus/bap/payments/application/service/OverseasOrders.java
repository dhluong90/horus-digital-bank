package com.horus.bap.payments.application.service;

import com.horus.bap.commons.binding.CreditorBinding;
import com.horus.bap.commons.binding.CreditorKeys;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemBody.Violation;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.OrderV2UseCase.Create;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.BillReferenceProtector;
import com.horus.bap.payments.application.port.out.FxQuoteStore;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.v2.FxQuote;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The overseas creditor of an order (M6, #333 to #335): what the order must carry, the quote it is confirmed on and what the hub is told.
 * The rules come from the corridor profile ({@link OverseasPolicy}); no country, route or purpose is named here, so a new corridor is a
 * profile change and the order runs the same process as a domestic one. Reads only until {@link #bind}, which the caller runs in the
 * transaction that stores the order, so a refused order leaves the quote free.
 */
public class OverseasOrders {

    private static final Pattern BIC = Pattern.compile("^[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?$");
    private static final Pattern IBAN = Pattern.compile("^[A-Z]{2}[0-9]{2}[A-Z0-9]{1,30}$");
    private static final Pattern PURPOSE = Pattern.compile("^[A-Z]{4}$");
    private static final Pattern COUNTRY = Pattern.compile("^[A-Z]{2}$");
    private static final Pattern ABA = Pattern.compile("^[0-9]{9}$");
    private static final Pattern IFSC = Pattern.compile("^[A-Z]{4}0[A-Z0-9]{6}$");
    /** Separates the parts of a sealed address; it cannot be typed into a form field. */
    private static final char UNIT = '\u001f';
    private static final List<String> ADDRESS_PARTS = List.of("streetName", "buildingNumber", "postCode", "townName", "country");
    /** The charge bearer an order says when none is chosen: the customer pays this bank's fee, the beneficiary the others. */
    static final String DEFAULT_BEARER = "SHAR";

    private final OverseasPolicy policy;
    private final OrderV2Policy orders;
    private final FxQuoteStore quotes;
    private final OrderV2Store store;
    private final ProxyLookupUseCase lookups;
    private final BillReferenceProtector seal;
    private final CreditorKeys keys;
    private final Counter bindingMismatch;

    /** @param seal seals the beneficiary of a SWIFT order at rest (AES-256-GCM, bound to the tenant), the same key as a bill reference */
    public OverseasOrders(OverseasPolicy policy, OrderV2Policy orders, FxQuoteStore quotes, OrderV2Store store, ProxyLookupUseCase lookups,
                          BillReferenceProtector seal, CreditorKeys keys, MeterRegistry meters) {
        this.keys = keys;
        this.bindingMismatch = Counter.builder("payments.overseas.binding.mismatch")
                .description("Orders refused because the creditor digest payment-process sent differs from the one payments makes; non-zero means drift between the two").register(meters);
        this.policy = policy;
        this.orders = orders;
        this.quotes = quotes;
        this.store = store;
        this.lookups = lookups;
        this.seal = seal;
    }

    /** True when the payment type is submitted at an overseas service level, so it may carry an OVERSEAS creditor. */
    public boolean handles(String paymentType) {
        return orders.serviceLevel(paymentType).map(policy::overseasLevel).orElse(false);
    }

    static ProblemException corridorNotAvailable() {
        return ProblemException.unprocessable("CORRIDOR_NOT_AVAILABLE", "Not available", "The bank does not send there this way.");
    }

    static boolean overCap(OverseasPolicy.Route rules, Money converted) {
        Money cap = rules.cap();
        return cap != null && (!cap.currency().equals(converted.currency()) || converted.amount().compareTo(cap.amount()) > 0);
    }

    /**
     * Checks the overseas creditor and the quote it names, and returns the creditor as it is stored: masked, with the quote id and
     * the amount the beneficiary receives. The checks run in the order the hub runs them (required, known, used, expired, matching,
     * cap), so a customer meets the same refusal here as at the hub, before anything is stored.
     */
    public Map<String, Object> creditor(Create c, Instant now) {
        Map<String, Object> in = c.creditor();
        String level = orders.serviceLevel(c.paymentType()).orElseThrow();
        String route = policy.routeOf(level).orElseThrow(() -> ProblemException.unprocessable("CREDITOR_KIND_NOT_ALLOWED",
                "Creditor not allowed", "Payment type " + c.paymentType() + " does not pay an overseas creditor."));
        if (!route.equals(text(in, "route"))) {
            throw ProblemException.unprocessable("CREDITOR_KIND_NOT_ALLOWED", "Creditor not allowed",
                    "Payment type " + c.paymentType() + " pays over route " + route + ".");
        }
        String country = text(in, "country");
        if (country == null || !COUNTRY.matcher(country).matches()) {
            throw ProblemException.validation("creditor.country", "is required, an ISO 3166 alpha-2 code");
        }
        OverseasPolicy.Corridor corridor = policy.corridor(country).orElseThrow(OverseasOrders::corridorNotAvailable);
        OverseasPolicy.Route rules = corridor.routes().get(route);
        if (rules == null) {
            throw corridorNotAvailable();
        }
        Money credit = creditAmount(in, corridor);
        FxQuote quote = usableQuote(c, in, level, country, credit, now);
        String bearer = bearer(in);
        FxQuote.FeeOption option = quote.optionFor(bearer).orElseThrow(() -> ProblemException.unprocessable("CHARGE_BEARER_NOT_OFFERED",
                "Fee choice not offered", "This quote does not offer that way of paying the charges."));
        if (!option.total().equals(c.amount())) {
            throw mismatch("The amount to debit is not the quote's total for the fee choice.");
        }
        if (overCap(rules, quote.convertedAmount())) {
            throw FxQuoteService.capExceeded(corridor, rules);
        }
        String purpose = purpose(in, rules);
        Map<String, Object> stored = new LinkedHashMap<>();
        stored.put("kind", "OVERSEAS");
        stored.put("route", route);
        stored.put("country", country);
        stored.put("beneficiary", beneficiary(c, in, rules, country, stored));
        stored.put("fxQuoteRef", quote.quoteId());
        stored.put("creditAmount", Map.of("currency", credit.currency().getCurrencyCode(), "amountMinor", credit.minorUnits()));
        stored.put("chargeBearer", bearer);
        if (purpose != null) {
            stored.put("purposeCode", purpose);
        }
        // Last, so every refusal above reaches the customer first. From here the beneficiary, the bank, the quote and the type are fixed.
        stored.put("creditorRef", boundRef(c, in));
        return stored;
    }

    /**
     * The keyed digest of what this order pays (ADR-0014), made here from the bytes received, with the key id payment-process used, and
     * compared with the one it sent. Payments never normalises or re-reads before it hashes. Any difference is one generic refusal that
     * does not say which field differed, and is counted. An unknown or purged key id is 503, never a plain account binding.
     */
    private String boundRef(Create c, Map<String, Object> in) {
        String sent = text(in, "creditorRef");
        String kid = CreditorBinding.kidOf(sent).orElseThrow(OverseasOrders::bindingRefused);
        var key = keys.find(c.tenantId(), kid).orElseThrow(() -> ProblemException.unavailable("CREDITOR_BINDING_UNAVAILABLE",
                "The key that binds this payment is not available. Nothing was stored; try again shortly."));
        String made;
        try {
            made = CreditorBinding.ref(key, c.tenantId(), c.paymentId(), c.paymentType(), boundFields(in));
        } catch (CreditorBinding.Invalid e) {
            bindingMismatch.increment();
            throw bindingRefused();
        }
        if (!MessageDigest.isEqual(made.getBytes(StandardCharsets.UTF_8), sent.getBytes(StandardCharsets.UTF_8))) {
            bindingMismatch.increment();
            throw bindingRefused();
        }
        return made;
    }

    /** True when the order holds its digest and the key it was made with is still held. A retired key stays held until the order cannot be signed any more. */
    public boolean bindingKeyHeld(PaymentOrderV2 order) {
        return SignBinding.bindingKid(order).flatMap(kid -> keys.find(order.tenantId(), kid)).isPresent();
    }

    static ProblemException bindingRefused() {
        return ProblemException.unprocessable("CREDITOR_BINDING_MISMATCH", "Beneficiary not confirmed",
                "The beneficiary could not be matched to what was confirmed. Start the payment again.");
    }

    /** The fields the digest covers, picked from what was received with no change; the quote goes by the name the digest uses. */
    private static Map<String, Object> boundFields(Map<String, Object> in) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : List.of("country", "beneficiary", "bank", "creditAmount", "chargeBearer", "purposeCode")) {
            if (in.containsKey(k)) {
                out.put(k, in.get(k));
            }
        }
        out.put("quoteId", in.get("fxQuoteRef"));
        return out;
    }

    private void sealedNumber(Map<String, Object> out, String tenant, String field, String clear) {
        if (clear != null) {
            out.put(field, BillReferenceProtector.mask(clear));
            out.put(field + "Enc", seal.seal(tenant, clear));
            out.put(field + "Key", seal.blindIndex(tenant, clear));
        }
    }

    /** Each word keeps its first letter, as the proxy name check shows a name: {@code Jane Roe} reads {@code J*** R**}. */
    static String maskName(String name) {
        StringBuilder out = new StringBuilder();
        for (String word : name.trim().split("\\s+")) {
            if (out.length() > 0) {
                out.append(' ');
            }
            int first = word.offsetByCodePoints(0, 1);
            out.append(word, 0, first).append("*".repeat(Math.max(1, word.codePointCount(first, word.length()))));
        }
        return out.toString();
    }

    private static String packAddress(Map<String, Object> address) {
        StringBuilder sb = new StringBuilder();
        for (String part : ADDRESS_PARTS) {
            if (sb.length() > 0 || !part.equals(ADDRESS_PARTS.get(0))) {
                sb.append(UNIT);
            }
            Object v = address.get(part);
            sb.append(v == null ? "" : v.toString());
        }
        return sb.toString();
    }

    private static Map<String, Object> unpackAddress(String packed) {
        Map<String, Object> out = new LinkedHashMap<>();
        String[] values = packed.split(String.valueOf(UNIT), -1);
        for (int i = 0; i < ADDRESS_PARTS.size() && i < values.length; i++) {
            if (!values[i].isEmpty()) {
                out.put(ADDRESS_PARTS.get(i), values[i]);
            }
        }
        return out;
    }

    private static Map<String, Object> clean(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> {
            if (v != null && !v.toString().isBlank()) {
                out.put(k.toString(), v);
            }
        });
        return out;
    }

    private Money creditAmount(Map<String, Object> in, OverseasPolicy.Corridor corridor) {
        Object raw = in.get("creditAmount");
        if (!(raw instanceof Map<?, ?> m) || m.get("currency") == null || !(m.get("amountMinor") instanceof Number n)) {
            throw ProblemException.validation("creditor.creditAmount", "is required: what the beneficiary receives");
        }
        // Minor units are whole numbers: a fraction is refused, never cut off.
        if (!(n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte || n instanceof BigInteger)
                || n instanceof BigInteger big && big.bitLength() > 63) {
            throw ProblemException.validation("creditor.creditAmount.amountMinor", "must be a whole number of minor units");
        }
        if (n.longValue() <= 0) {
            throw ProblemException.validation("creditor.creditAmount", "is required: what the beneficiary receives");
        }
        if (!corridor.currency().equals(m.get("currency").toString())) {
            throw ProblemException.validation("creditor.creditAmount.currency", "must be " + corridor.currency() + " for " + corridor.name());
        }
        return Money.ofMinor(corridor.currency(), n.longValue());
    }

    private FxQuote usableQuote(Create c, Map<String, Object> in, String level, String country, Money credit, Instant now) {
        String id = text(in, "fxQuoteRef");
        if (id == null) {
            throw ProblemException.unprocessable("FX_QUOTE_REQUIRED", "A firm quote is needed", "Ask for a rate and confirm on it.");
        }
        FxQuote q = quotes.find(c.tenantId(), id).orElseThrow(() -> ProblemException.unprocessable("FX_QUOTE_UNKNOWN", "Unknown quote",
                "That rate is not known. Ask for a new one."));
        if (q.taken()) {
            throw ProblemException.unprocessable("FX_QUOTE_USED", "Quote already used", "That rate was used for another payment. Ask for a new one.");
        }
        if (q.expiredAt(now)) {
            throw expired();
        }
        boolean matches = q.partyId().equals(c.partyId()) && q.debtorAccountId().equals(c.debtorAccountId()) && q.serviceLevel().equals(level)
                && q.country().equals(country) && q.creditAmount().equals(credit);
        if (!matches) {
            throw mismatch("That rate was taken for another customer, account, country or amount.");
        }
        return q;
    }

    static ProblemException expired() {
        return ProblemException.unprocessable("FX_QUOTE_EXPIRED", "This rate has expired", "Rates move. Ask for a new one to continue.");
    }

    private static ProblemException mismatch(String detail) {
        return ProblemException.unprocessable("FX_QUOTE_MISMATCH", "Quote does not match", detail);
    }

    private static String bearer(Map<String, Object> in) {
        String b = text(in, "chargeBearer");
        if (b == null) {
            return DEFAULT_BEARER;
        }
        // The channel says it the way the quote shows it (OUR, SHA, BEN); the order and the hub say DEBT, SHAR, CRED. Both are taken.
        return switch (b) {
            case "OUR" -> "DEBT";
            case "SHA" -> "SHAR";
            case "BEN" -> "CRED";
            default -> b;
        };
    }

    private static String purpose(Map<String, Object> in, OverseasPolicy.Route rules) {
        String code = text(in, "purposeCode");
        if (code == null) {
            if (rules.purposeRequired()) {
                throw new ProblemException(422, "PURPOSE_REQUIRED", "Purpose needed", "This payment needs a purpose.",
                        List.of(new Violation("creditor.purposeCode", "REQUIRED", "choose one of the purposes offered")));
            }
            return null;
        }
        boolean offered = rules.purposes().isEmpty() ? PURPOSE.matcher(code).matches() : rules.purposes().containsKey(code);
        if (!offered) {
            throw new ProblemException(422, "PURPOSE_NOT_ALLOWED", "Purpose not offered", "That purpose is not offered for this payment.",
                    List.of(new Violation("creditor.purposeCode", "INVALID", "choose one of the purposes offered")));
        }
        return code;
    }

    /** The beneficiary as stored: a name check from the lookup on a PayNow route, the checked fields on a SWIFT route. */
    private Map<String, Object> beneficiary(Create c, Map<String, Object> in, OverseasPolicy.Route rules, String country,
                                            Map<String, Object> stored) {
        Map<String, Object> b = map(in.get("beneficiary"));
        Map<String, Object> proxy = map(b.get("proxy"));
        if (!proxy.isEmpty() || !rules.identifierMethods().isEmpty()) {
            return proxyBeneficiary(c, proxy, rules, country, stored);
        }
        Map<String, Object> bank = map(in.get("bank"));
        List<Violation> missing = new ArrayList<>();
        for (OverseasPolicy.Field f : rules.beneficiaryFields()) {
            String problem = check(f, b, bank);
            if (problem != null) {
                missing.add(new Violation(field(f), problem, problem.equals("REQUIRED") ? "is required for " + country : "is not valid"));
            }
        }
        if (!missing.isEmpty()) {
            throw new ProblemException(422, "BENEFICIARY_INCOMPLETE", "Beneficiary details needed",
                    "The details of the beneficiary do not fit what " + country + " needs.", missing);
        }
        // The beneficiary is sealed at rest (AES-256-GCM, tenant-bound); the order keeps only a masked copy to read and a keyed index to
        // bind a signature to. The hub gets the clear values from the sealed copy when the order is sent (open).
        Map<String, Object> out = new LinkedHashMap<>();
        String tenant = c.tenantId();
        String name = text(b, "name");
        if (name != null) {
            out.put("name", maskName(name));
            out.put("nameEnc", seal.seal(tenant, name));
        }
        Map<String, Object> address = clean(map(b.get("address")));
        if (!address.isEmpty()) {
            out.put("addressEnc", seal.seal(tenant, packAddress(address)));
        }
        sealedNumber(out, tenant, "accountNumber", text(b, "accountNumber"));
        sealedNumber(out, tenant, "iban", text(b, "iban"));
        Map<String, Object> keptBank = clean(bank);
        if (!keptBank.isEmpty()) {
            stored.put("bank", keptBank);
        }
        return out;
    }

    /** A PayNow beneficiary is the lookup the customer confirmed: its masked name and bank, never what was typed. */
    private Map<String, Object> proxyBeneficiary(Create c, Map<String, Object> proxy, OverseasPolicy.Route rules, String country,
                                                 Map<String, Object> stored) {
        String method = text(proxy, "method");
        String value = text(proxy, "value");
        String lookupId = text(proxy, "proxyLookupId");
        if (method == null || !rules.identifierMethods().contains(method) || value == null) {
            throw new ProblemException(422, "BENEFICIARY_INCOMPLETE", "Beneficiary details needed", "Name the beneficiary by one of the ways offered.",
                    List.of(new Violation("creditor.beneficiary.proxy", "REQUIRED", "method one of " + rules.identifierMethods() + " and a value")));
        }
        boolean nameCheck = orders.nameCheckRequired(c.paymentType());
        if (lookupId == null) {
            throw new NameCheckRequired();
        }
        ProxyLookup lookup = lookups.requireUsable(c.tenantId(), lookupId, c.partyId(), nameCheck, false);
        if (store.proxyLookupUsed(c.tenantId(), lookup.lookupId())) {
            throw new ProxyLookupMismatch();
        }
        boolean same = method.equals(lookup.method()) && value.trim().equals(lookup.proxyValue())
                && lookup.bankCode() != null && lookup.bankCode().length() >= 6 && country.equals(lookup.bankCode().substring(4, 6));
        if (!same) {
            throw new ProxyLookupMismatch();
        }
        stored.put("proxyLookupId", lookup.lookupId());
        // The lookup keeps the bank; it is never copied to the order a channel reads.
        Map<String, Object> out = new LinkedHashMap<>();
        put(out, "name", lookup.payeeNameMasked());
        out.put("proxy", Map.of("method", method, "value", lookup.maskedProxyValue()));
        return out;
    }

    private static String check(OverseasPolicy.Field f, Map<String, Object> b, Map<String, Object> bank) {
        return switch (f) {
            case NAME -> text(b, "name") == null ? "REQUIRED" : null;
            case ADDRESS -> {
                Map<String, Object> a = map(b.get("address"));
                yield text(a, "townName") == null || text(a, "country") == null ? "REQUIRED"
                        : COUNTRY.matcher(text(a, "country")).matches() ? null : "INVALID";
            }
            case ACCOUNT_NUMBER -> text(b, "accountNumber") == null ? "REQUIRED" : null;
            case IBAN -> text(b, "iban") == null ? "REQUIRED" : validIban(text(b, "iban")) ? null : "INVALID";
            case BANK_BIC -> text(bank, "bic") == null ? "REQUIRED" : BIC.matcher(text(bank, "bic")).matches() ? null : "INVALID";
            case BANK_CLEARING_CODE -> text(bank, "localClearingCode") == null ? "REQUIRED" : null;
            case BANK_ABA -> text(bank, "localClearingCode") == null ? "REQUIRED" : validAba(text(bank, "localClearingCode")) ? null : "INVALID";
            case BANK_IFSC -> text(bank, "localClearingCode") == null ? "REQUIRED"
                    : IFSC.matcher(text(bank, "localClearingCode")).matches() ? null : "INVALID";
        };
    }

    private static String field(OverseasPolicy.Field f) {
        return switch (f) {
            case NAME -> "creditor.beneficiary.name";
            case ADDRESS -> "creditor.beneficiary.address";
            case ACCOUNT_NUMBER -> "creditor.beneficiary.accountNumber";
            case IBAN -> "creditor.beneficiary.iban";
            case BANK_BIC -> "creditor.bank.bic";
            case BANK_CLEARING_CODE, BANK_ABA, BANK_IFSC -> "creditor.bank.localClearingCode";
        };
    }

    /** A US ABA routing number: nine digits whose weighted sum (3, 7, 1 repeated) is a multiple of ten. */
    static boolean validAba(String aba) {
        if (!ABA.matcher(aba).matches()) {
            return false;
        }
        int[] w = {3, 7, 1, 3, 7, 1, 3, 7, 1};
        int sum = 0;
        for (int i = 0; i < 9; i++) {
            sum += (aba.charAt(i) - '0') * w[i];
        }
        return sum % 10 == 0;
    }

    /** ISO 13616 shape and check digits (mod 97). */
    static boolean validIban(String iban) {
        if (!IBAN.matcher(iban).matches()) {
            return false;
        }
        String rearranged = iban.substring(4) + iban.substring(0, 4);
        StringBuilder digits = new StringBuilder();
        for (char ch : rearranged.toCharArray()) {
            digits.append(Character.isDigit(ch) ? String.valueOf(ch) : String.valueOf(Character.digit(ch, 36)));
        }
        return new BigInteger(digits.toString()).mod(BigInteger.valueOf(97)).intValue() == 1;
    }

    // ---- bind, submit ------------------------------------------------------------------------------------------------

    /** Marks the quote taken by the order; run in the transaction that stores the order. A quote taken since it was checked refuses the order. */
    public void bind(PaymentOrderV2 order, Instant at) {
        String id = order.creditorField("fxQuoteRef");
        if (quotes.findForUpdate(order.tenantId(), id).isEmpty() || !quotes.bind(order.tenantId(), id, order.paymentId(), at)) {
            throw ProblemException.unprocessable("FX_QUOTE_USED", "Quote already used", "That rate was used for another payment. Ask for a new one.");
        }
    }

    /**
     * Why the order must not go to the hub, or empty when it may. A quote that lapsed while the customer confirmed (the step-up takes
     * time) ends the order before submission: the hub would refuse it, and the customer is better told at once. The server's clock
     * decides; the countdown on a screen is display only.
     */
    public Optional<String> refusalBeforeSubmit(PaymentOrderV2 order, Instant now) {
        Optional<FxQuote> q = quotes.findByPayment(order.tenantId(), order.paymentId());
        if (q.isEmpty()) {
            return Optional.of("FX_QUOTE_UNKNOWN");
        }
        return q.get().expiredAt(now) ? Optional.of("FX_QUOTE_EXPIRED") : Optional.empty();
    }

    /** The quote's expiry, which the submission's deadline may not pass (hub contract: a late receipt never executes at a stale rate). */
    public Optional<Instant> quoteExpiry(PaymentOrderV2 order) {
        return quotes.findByPayment(order.tenantId(), order.paymentId()).map(FxQuote::expiresAt);
    }

    /** The beneficiary of a SWIFT order as the hub is told it: opened from the sealed copy, for the instruction only. */
    public record Beneficiary(String name, String accountNumber, String iban, String bic, String clearingCode, Map<String, Object> address) {
    }

    public Beneficiary open(PaymentOrderV2 o) {
        Map<String, Object> b = map(o.creditor().get("beneficiary"));
        Map<String, Object> bank = map(o.creditor().get("bank"));
        String tenant = o.tenantId();
        return new Beneficiary(opened(tenant, b, "name"), opened(tenant, b, "accountNumber"), opened(tenant, b, "iban"), text(bank, "bic"),
                text(bank, "localClearingCode"), text(b, "addressEnc") == null ? Map.of() : unpackAddress(seal.open(tenant, text(b, "addressEnc"))));
    }

    private String opened(String tenant, Map<String, Object> b, String field) {
        String sealed = text(b, field + "Enc");
        return sealed != null ? seal.open(tenant, sealed) : text(b, field);
    }

    /** What the hub is told beyond a domestic order. */
    public PaymentHub.Overseas hubExtras(PaymentOrderV2 o) {
        Beneficiary b = open(o);
        return new PaymentHub.Overseas(o.creditorField("fxQuoteRef"), o.partyId(), o.creditorField("purposeCode"),
                o.creditorField("chargeBearer"), b.iban(), b.bic(), b.address());
    }

    /** What the beneficiary receives: the amount the hub's instruction carries, as the quote was taken for it. */
    public Money creditAmount(PaymentOrderV2 o) {
        Map<String, Object> m = map(o.creditor().get("creditAmount"));
        return Money.ofMinor(m.get("currency").toString(), ((Number) m.get("amountMinor")).longValue());
    }

    // ---- helpers -----------------------------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    static String text(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null || v.toString().isBlank() ? null : v.toString().trim();
    }

    private static void put(Map<String, Object> m, String key, String value) {
        if (value != null) {
            m.put(key, value);
        }
    }
}
