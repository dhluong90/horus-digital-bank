package com.horus.bap.paymentprocess.domain.model;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The payment types this process runs and how each one is set up (profile {@code paymentTypes}, ADR-0009). A type that is
 * not listed is not active. The process has no code branch per type: everything that differs comes from here.
 */
public final class PaymentTypeCatalog {

    /**
     * How one payment type runs.
     *
     * @param methodKind the creditor validation method of {@code pay-account-validation-v1} and {@code pay-payee-confirmation}
     * @param creditor   what the command must carry for the creditor
     * @param route      for an overseas type, the hub route payments checks the order against (for example PAYNOW_XB or SWIFT); empty otherwise
     */
    public record Settings(String methodKind, CreditorKind creditor, String route) {
        public Settings(String methodKind, CreditorKind creditor) {
            this(methodKind, creditor, null);
        }

        public Settings {
            route = route == null || route.isBlank() ? null : route;
            if (creditor == CreditorKind.OVERSEAS && route == null) {
                throw new IllegalArgumentException("an overseas payment type needs a route");
            }
            Objects.requireNonNull(methodKind, "methodKind");
            Objects.requireNonNull(creditor, "creditor");
            if (methodKind.isBlank()) {
                throw new IllegalArgumentException("methodKind must not be blank");
            }
        }
    }

    private final Map<String, Settings> types;

    public PaymentTypeCatalog(Map<String, Settings> types) {
        this.types = Map.copyOf(types);
    }

    public Optional<Settings> find(String paymentType) {
        return paymentType == null ? Optional.empty() : Optional.ofNullable(types.get(paymentType));
    }

    /** The types that pay one of the customer's own accounts; their money stays with the customer. */
    public java.util.Set<String> ownAccountTypes() {
        return types.entrySet().stream().filter(e -> e.getValue().creditor() == CreditorKind.OWN_ACCOUNT)
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
