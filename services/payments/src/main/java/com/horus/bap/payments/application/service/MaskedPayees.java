package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.OrderV2Store.PayeeName;
import com.horus.bap.payments.domain.model.HolderNameMask;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Who was paid, as a person may read it (#723). Every reader that shows or tells a payee asks here and not the order's own columns, so no
 * kind of payment loses its name. A name is masked by {@link HolderNameMask}; a biller shows in full, as it is a company of the bank's own list.
 */
public class MaskedPayees {

    private static final Pattern STARS = Pattern.compile("\\*+");

    private final OrderV2Store orders;

    public MaskedPayees(OrderV2Store orders) {
        this.orders = orders;
    }

    /** The payee by payment id, in one query, for staff, alerts and events. A payment without a name, or with only white space, is left out. */
    public Map<String, String> of(String tenantId, List<String> paymentIds) {
        return read(tenantId, paymentIds, MaskedPayees::shown);
    }

    /** The payee of one payment, for staff, alerts and events, or null when it has no name. */
    public String of(String tenantId, String paymentId) {
        return of(tenantId, List.of(paymentId)).get(paymentId);
    }

    /**
     * The payee as the paying customer saw it when they confirmed. It differs from {@link #of} for a scanned QR only, where the app shows the
     * merchant name of the code. For that customer's own screens; the merchant name is unchecked text, so nothing else may use this.
     */
    public Map<String, String> asConfirmed(String tenantId, List<String> paymentIds) {
        return read(tenantId, paymentIds, p -> blank(p.qrMerchant()) ? shown(p) : p.qrMerchant());
    }

    /** One payment of {@link #asConfirmed(String, List)}, or null when it has no name. */
    public String asConfirmed(String tenantId, String paymentId) {
        return asConfirmed(tenantId, List.of(paymentId)).get(paymentId);
    }

    private Map<String, String> read(String tenantId, List<String> paymentIds, Function<PayeeName, String> as) {
        Map<String, String> payees = new LinkedHashMap<>();
        orders.payeeNames(tenantId, paymentIds).forEach((id, p) -> {
            String name = as.apply(p);
            if (!blank(name)) {
                payees.put(id, name);
            }
        });
        return payees;
    }

    private static String shown(PayeeName p) {
        if (p.biller()) {
            return p.name();
        }
        // A name a lookup or the order masked already has as many stars as letters; every payee gets three, so one person reads one way.
        String masked = HolderNameMask.mask(blank(p.name()) ? p.qrMerchant() : p.name());
        return masked == null ? null : STARS.matcher(masked).replaceAll("***");
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
