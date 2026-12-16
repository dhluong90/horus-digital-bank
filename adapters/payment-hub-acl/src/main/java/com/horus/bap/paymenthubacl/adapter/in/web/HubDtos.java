package com.horus.bap.paymenthubacl.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase.HubRefusal;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase.OrderStatus;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase.SubmitAck;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Availability;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistration;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistrationRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyResolved;
import com.horus.bap.paymenthubacl.domain.model.Mandate;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.RecallView;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** JSON shapes of {@code libs/adapter-sdk/api/payment-hub-acl.yaml}. */
final class HubDtos {

    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");
    private static final Set<String> KINDS = Set.of("ACCOUNT", "PROXY", "IBAN");

    private HubDtos() {
    }

    record MoneyDto(String currency, Long amountMinor) {
        static MoneyDto of(Money m) {
            return new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record DebtorDto(String accountId, String name, Map<String, Object> address) {
    }

    record CreditorDto(String kind, String proxyLookupId, String accountId, String bankCode, String iban, String bic, String name,
                       Map<String, Object> address, String chargeBearer) {
    }

    record PaymentInstructionDto(String paymentId, String endToEndId, String uetr, String serviceLevel, MoneyDto amount,
                                 LocalDate requestedExecutionDate, Instant validUntil, DebtorDto debtor, CreditorDto creditor,
                                 String remittanceInformation, String purposeCode, String fxQuoteId, String holdReference,
                                 Map<String, Object> channelContext) {

        /** Checks the contract's required fields and formats; 400 VALIDATION_FAILED lists every violation. */
        PaymentInstruction toDomain() {
            List<ProblemBody.Violation> v = new ArrayList<>();
            required(v, "paymentId", paymentId, 64);
            required(v, "endToEndId", endToEndId, 35);
            if (uetr == null || !isUuid(uetr)) {
                v.add(new ProblemBody.Violation("uetr", "INVALID", "must be a UUID"));
            }
            ServiceLevel level = parseLevel(v, serviceLevel);
            if (amount == null || amount.currency() == null || !CURRENCY.matcher(amount.currency()).matches()
                    || amount.amountMinor() == null || amount.amountMinor() < 1) {
                v.add(new ProblemBody.Violation("amount", "INVALID", "currency is ISO 4217 and amountMinor is at least 1"));
            }
            if (validUntil == null) {
                v.add(new ProblemBody.Violation("validUntil", "REQUIRED", "is required"));
            }
            if (debtor == null || blank(debtor.accountId()) || blank(debtor.name())) {
                v.add(new ProblemBody.Violation("debtor", "REQUIRED", "accountId and name are required"));
            }
            if (creditor == null || creditor.kind() == null || !KINDS.contains(creditor.kind())) {
                v.add(new ProblemBody.Violation("creditor.kind", "INVALID", "must be ACCOUNT, PROXY or IBAN"));
            } else if (("PROXY".equals(creditor.kind()) && blank(creditor.proxyLookupId()))
                    || ("ACCOUNT".equals(creditor.kind()) && blank(creditor.accountId()))
                    || ("IBAN".equals(creditor.kind()) && blank(creditor.iban()))) {
                v.add(new ProblemBody.Violation("creditor", "REQUIRED", "the field for kind " + creditor.kind() + " is required"));
            }
            if (!v.isEmpty()) {
                throw badRequest(v);
            }
            Money money = Money.ofMinor(amount.currency(), amount.amountMinor());
            PaymentInstruction.Creditor c = new PaymentInstruction.Creditor(creditor.kind(), creditor.accountId(), creditor.bankCode(),
                    creditor.iban(), creditor.bic(), creditor.proxyLookupId(), creditor.name());
            return new PaymentInstruction(paymentId, endToEndId, uetr, level, money, requestedExecutionDate, validUntil,
                    debtor.accountId(), debtor.name(), c, remittanceInformation, purposeCode, holdReference);
        }
    }

    static ServiceLevel parseLevel(List<ProblemBody.Violation> v, String level) {
        try {
            return ServiceLevel.valueOf(level);
        } catch (IllegalArgumentException | NullPointerException e) {
            v.add(new ProblemBody.Violation("serviceLevel", "INVALID", "must be INSTANT, GIRO, HIGH_VALUE, XB_PAYNOW or SWIFT"));
            return null;
        }
    }

    static ProblemException badRequest(List<ProblemBody.Violation> v) {
        return new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "The request does not match the contract.", v);
    }

    private static void required(List<ProblemBody.Violation> v, String field, String value, int max) {
        if (blank(value) || value.length() > max) {
            v.add(new ProblemBody.Violation(field, "INVALID", "is required, at most " + max + " characters"));
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean isUuid(String s) {
        try {
            return UUID.fromString(s).toString().equalsIgnoreCase(s);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    record SubmitAckDto(String paymentId, String endToEndId, String uetr, String hubReference, String ackStatus, Instant acknowledgedAt,
                        Boolean holdConsumedByHub) {
        static SubmitAckDto of(SubmitAck a) {
            return new SubmitAckDto(a.paymentId(), a.endToEndId(), a.uetr(), a.hubReference(), a.ackStatus().name(), a.acknowledgedAt(),
                    a.holdConsumedByHub());
        }
    }

    /** RFC 9457 problem with the hub's canonical reason (HubProblem). */
    record HubProblemDto(String type, String title, int status, String code, String detail, String instance, String correlationId,
                         String reasonCode, String isoReasonCode, String hubReference) {
        static HubProblemDto of(HubRefusal r, String instance) {
            return new HubProblemDto("https://errors.horus.bank/" + r.code().toLowerCase(Locale.ROOT).replace('_', '-'), r.title(), 422,
                    r.code(), r.detail(), instance, Correlation.current(), r.reasonCode(), r.isoReasonCode(), r.hubReference());
        }
    }

    record PaymentOrderStatusDto(String paymentId, String endToEndId, String uetr, String hubReference, String hubStatus,
                                 @JsonProperty("final") boolean finalStatus, boolean submissionSeen, String reasonCode,
                                 String isoReasonCode, Instant validUntil, Instant statusAt, Long hubSequence,
                                 Boolean holdConsumedByHub) {
        static PaymentOrderStatusDto of(OrderStatus s) {
            return new PaymentOrderStatusDto(s.paymentId(), s.endToEndId(), s.uetr(), s.hubReference(), s.hubStatus().name(),
                    s.finalStatus(), s.submissionSeen(), s.reasonCode(), s.isoReasonCode(), s.validUntil(), s.statusAt(), s.hubSequence(),
                    s.holdConsumedByHub());
        }
    }

    record RecallRequestDto(String reason, String caseReference, Instant customerDeclarationAt, String additionalInformation) {
    }

    record RecallDto(String recallId, String endToEndId, String status, String reasonCode, String isoReasonCode, Instant requestedAt,
                     Instant answeredAt) {
        static RecallDto of(RecallView r) {
            return new RecallDto(r.recallId(), r.endToEndId(), r.status(),
                    com.horus.bap.paymenthubacl.domain.model.ReasonCodes.canonical(r.isoReasonCode()), r.isoReasonCode(),
                    r.requestedAt(), r.answeredAt());
        }
    }

    record ProxyLookupRequestDto(String proxyType, String proxyValue, String destinationCountry) {
    }

    record ProxyLookupDto(String lookupId, String maskedName, String bankCode, Instant expiresAt) {
        static ProxyLookupDto of(ProxyResolved r) {
            return new ProxyLookupDto(r.lookupId(), r.maskedName(), r.bankCode(), r.expiresAt());
        }
    }

    /** Proxy formats a customer can register: E.164 mobile, NRIC/FIN, UEN. */
    private static final Map<String, Pattern> REGISTRABLE = Map.of(
            "MOBILE", Pattern.compile("^\\+[1-9][0-9]{7,14}$"),
            "NRIC", Pattern.compile("^[STFGM][0-9]{7}[A-Z]$", Pattern.CASE_INSENSITIVE),
            "UEN", Pattern.compile("^[0-9A-Z]{9,10}$", Pattern.CASE_INSENSITIVE));

    record ProxyRegistrationRequestDto(String proxyType, String proxyValue, String customerId, String accountId,
                                       String accountHolderName) {

        /** Checks the contract's fields and the proxy's format; 400 VALIDATION_FAILED lists every violation. */
        ProxyRegistrationRequest toDomain() {
            List<ProblemBody.Violation> v = new ArrayList<>();
            Pattern format = proxyType == null ? null : REGISTRABLE.get(proxyType);
            if (format == null) {
                v.add(new ProblemBody.Violation("proxyType", "INVALID", "must be MOBILE, NRIC or UEN"));
            } else if (proxyValue == null || !format.matcher(proxyValue.strip()).matches()) {
                v.add(new ProblemBody.Violation("proxyValue", "INVALID", "is not a valid " + proxyType));
            }
            required(v, "customerId", customerId, 64);
            required(v, "accountId", accountId, 64);
            required(v, "accountHolderName", accountHolderName, 140);
            if (!v.isEmpty()) {
                throw badRequest(v);
            }
            return new ProxyRegistrationRequest(proxyType, proxyValue.strip(), customerId, accountId, accountHolderName.strip());
        }
    }

    record ProxyRegistrationDto(String registrationId, String proxyType, String proxyValue, String customerId, String accountId,
                                String maskedName, Instant registeredAt) {
        static ProxyRegistrationDto of(ProxyRegistration r) {
            return new ProxyRegistrationDto(r.registrationId(), r.proxyType(), r.proxyValue(), r.customerId(), r.accountId(),
                    r.maskedName(), r.registeredAt());
        }
    }

    record ProxyRegistrationListDto(List<ProxyRegistrationDto> registrations) {
    }

    /** {@code customerId} on a list or a removal: required, at most 64 characters. */
    static String customerId(String customerId) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        required(v, "customerId", customerId, 64);
        if (!v.isEmpty()) {
            throw badRequest(v);
        }
        return customerId;
    }

    record ServiceLevelAvailabilityDto(String serviceLevel, String state, boolean acceptsSubmissions, LocalDate businessDate,
                                       Instant nextOpenAt) {
        static ServiceLevelAvailabilityDto of(Availability a) {
            return new ServiceLevelAvailabilityDto(a.serviceLevel().name(), a.state(), a.acceptsSubmissions(), a.businessDate(),
                    a.nextOpenAt());
        }
    }

    record HubAvailabilityDto(List<ServiceLevelAvailabilityDto> serviceLevels, Instant checkedAt) {
    }

    // ---- GIRO mandates (#313, #314) ----------------------------------------------------------------------------------

    record MandateDto(String mandateId, long version, String status, String customerId, String accountId, String billerId,
                      String billerName, String billerReference, MoneyDto requestedLimit, MoneyDto perDebitLimit, Instant requestedAt,
                      Instant requestExpiresAt, Instant decidedAt, String endedBy, Boolean suspended,
                      String suspendedReason) {
        static MandateDto of(Mandate m) {
            return new MandateDto(m.mandateId(), m.version(), m.status().name(), m.customerId(), m.accountId(), m.billerId(),
                    m.billerName(), m.billerReference(), MoneyDto.of(m.requestedLimit()),
                    m.perDebitLimit() == null ? null : MoneyDto.of(m.perDebitLimit()), m.requestedAt(), m.requestExpiresAt(),
                    m.decidedAt(), m.endedBy(), m.suspended() ? Boolean.TRUE : null, m.suspendedReason());
        }
    }

    record MandateListDto(List<MandateDto> mandates) {
    }

    /** Approve and set-limit: the customer and the new per-debit limit. */
    record MandateLimitDto(String customerId, MoneyDto perDebitLimit, String stepUpReference) {

        /** True when the caller named the step-up it verified for this change (hub contract 1.2). */
        boolean proved() {
            return stepUpReference != null && !stepUpReference.isBlank() && stepUpReference.length() <= 64;
        }

        Money limit() {
            List<ProblemBody.Violation> v = new ArrayList<>();
            required(v, "customerId", customerId, 64);
            if (perDebitLimit == null || perDebitLimit.currency() == null || !CURRENCY.matcher(perDebitLimit.currency()).matches()
                    || perDebitLimit.amountMinor() == null || perDebitLimit.amountMinor() < 1) {
                v.add(new ProblemBody.Violation("perDebitLimit", "INVALID", "currency is ISO 4217 and amountMinor is at least 1"));
            }
            if (!v.isEmpty()) {
                throw badRequest(v);
            }
            return Money.ofMinor(perDebitLimit.currency(), perDebitLimit.amountMinor());
        }
    }

    record AccountStateDto(String accountId, String accountState, Long stateVersion) {

        void validate() {
            List<ProblemBody.Violation> v = new ArrayList<>();
            required(v, "accountId", accountId, 34);
            if (accountState == null || !List.of("FROZEN", "RESTRICTED", "ACTIVE", "CLOSED").contains(accountState)) {
                v.add(new ProblemBody.Violation("accountState", "INVALID", "must be FROZEN, RESTRICTED, ACTIVE or CLOSED"));
            }
            if (stateVersion == null || stateVersion < 0) {
                v.add(new ProblemBody.Violation("stateVersion", "INVALID", "is required and must not be negative"));
            }
            if (!v.isEmpty()) {
                throw badRequest(v);
            }
        }
    }

    record AccountStateResultDto(int affected, List<String> mandateIds) {
    }

    /** Reject and cancel: the customer only. */
    record MandateCustomerDto(String customerId) {

        String customer() {
            List<ProblemBody.Violation> v = new ArrayList<>();
            required(v, "customerId", customerId, 64);
            if (!v.isEmpty()) {
                throw badRequest(v);
            }
            return customerId;
        }
    }

    static Mandate.Status parseMandateStatus(String status) {
        if (status == null) {
            return null;
        }
        try {
            return Mandate.Status.valueOf(status);
        } catch (IllegalArgumentException e) {
            throw badRequest(List.of(new ProblemBody.Violation("status", "INVALID",
                    "must be PENDING_APPROVAL, ACTIVE, REJECTED, EXPIRED or CANCELLED")));
        }
    }
}
