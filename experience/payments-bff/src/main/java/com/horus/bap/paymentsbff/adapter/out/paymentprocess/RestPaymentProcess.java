package com.horus.bap.paymentsbff.adapter.out.paymentprocess;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.application.port.out.TokenExchange;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.HeldPayment;
import com.horus.bap.paymentsbff.domain.model.PaymentToConfirm;
import com.horus.bap.paymentsbff.domain.model.PaymentsForCustomer;
import com.horus.bap.paymentsbff.domain.model.OverseasView;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentTypes;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Calls payment-process: the start with a token exchanged for the customer's (ADR-0011), the reads with this service's token and the customer in a verified header (until #456). Its codes are mapped to the channel's codes; no retry (T-08). */
public class RestPaymentProcess implements PaymentProcess {

    private static final String OWN = PaymentTypes.OWN_TRANSFER;
    static final String PAYNOW_PROXY = PaymentTypes.PAYNOW_PROXY;
    static final String SGQR = PaymentTypes.SGQR;
    /** A bill, including the bank's own card or loan (#310): the channel type and the payments type of the bank profile. */
    static final String BILL = "BILL";
    private static final String BILL_TYPE = PaymentTypes.BILL;
    private static final String OTHER_BANK = PaymentTypes.OTHER_BANK;
    /** The payments type of a PayNow proxy or SGQR payment; the channel types PAYNOW_PROXY and SGQR both map to it. */
    private static final String PROXY = PaymentTypes.PROXY;

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;
    private final TokenExchange exchange;
    private final int exchangeRetryAfterSeconds;
    private final Map<String, String> channelByClient;
    private final String duplicateAnswerScope;
    private final String heldReadScope;
    private final Map<String, String> proxyPaymentTypes;
    private final PaymentTypes types;

    public RestPaymentProcess(RestClient client, ObjectMapper json, ServiceTokenProvider tokens, TokenExchange exchange, int exchangeRetryAfterSeconds,
                              Map<String, String> channelByClient, String duplicateAnswerScope) {
        this(client, json, tokens, exchange, exchangeRetryAfterSeconds, channelByClient, duplicateAnswerScope, "svc:payment.read tenant");
    }

    public RestPaymentProcess(RestClient client, ObjectMapper json, ServiceTokenProvider tokens, TokenExchange exchange, int exchangeRetryAfterSeconds,
                              Map<String, String> channelByClient, String duplicateAnswerScope, String heldReadScope) {
        this(client, json, tokens, exchange, exchangeRetryAfterSeconds, channelByClient, duplicateAnswerScope, heldReadScope, Map.of());
    }

    /** @param proxyPaymentTypes configured channel types paid like a PayNow proxy, each with the profile payment type it starts (#340) */
    public RestPaymentProcess(RestClient client, ObjectMapper json, ServiceTokenProvider tokens, TokenExchange exchange, int exchangeRetryAfterSeconds,
                              Map<String, String> channelByClient, String duplicateAnswerScope, String heldReadScope,
                              Map<String, String> proxyPaymentTypes) {
        this.proxyPaymentTypes = Map.copyOf(proxyPaymentTypes);
        this.types = new PaymentTypes(proxyPaymentTypes);
        this.duplicateAnswerScope = duplicateAnswerScope;
        this.heldReadScope = heldReadScope;
        this.channelByClient = Map.copyOf(channelByClient);
        this.client = client;
        this.json = json;
        this.tokens = tokens;
        this.exchange = exchange;
        this.exchangeRetryAfterSeconds = exchangeRetryAfterSeconds;
    }

    record MoneyDto(String currency, long amountMinor) {
    }

    record Remittance(String unstructured) {
    }

    /** The creditor as payment-process takes it: an account at another bank, or (kind OVERSEAS) a beneficiary abroad passed through as typed. */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    record CreditorDto(String kind, String accountNumber, String bankCode, String name, String country, Map<String, Object> beneficiary,
                       Map<String, Object> bank, String quoteId, MoneyDto creditAmount, String chargeBearer, String purposeCode,
                       String proxyLookupId) {
        CreditorDto(String accountNumber, String bankCode, String name) {
            this(null, accountNumber, bankCode, name, null, null, null, null, null, null, null, null);
        }

        static CreditorDto of(PaymentProcess.Overseas o) {
            return new CreditorDto("OVERSEAS", null, null, null, o.country(), o.beneficiary(), o.bank(), o.quoteId(),
                    new MoneyDto(o.creditAmount().currency().getCurrencyCode(), o.creditAmount().minorUnits()), o.chargeBearer(), o.purposeCode(),
                    o.proxyLookupId());
        }

        /** The beneficiary is personal data: never printed. */
        @Override
        public String toString() {
            return "CreditorDto[kind=" + kind + ", country=" + country + ", quoteId=" + quoteId + "]";
        }
    }

    /** The masked view of a beneficiary abroad. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record OverseasViewDto(String country, String bank, String nameMasked, String accountMasked, String quoteId, MoneyDto creditAmount) {
        OverseasView toDomain() {
            return new OverseasView(country, bank, nameMasked, accountMasked, quoteId,
                    creditAmount == null ? null : Money.ofMinor(creditAmount.currency(), creditAmount.amountMinor()));
        }
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record RecurrenceDto(String frequency, Integer interval, Integer count, java.time.LocalDate endDate, String businessDayRule) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record ScheduleDto(RecurrenceDto recurrence) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record Command(String paymentType, String debtorAccountId, String creditorAccountId, CreditorDto creditorAccount,
                   MoneyDto instructedAmount, Remittance remittanceInformation, String endToEndId, String payeeId,
                   String proxyLookupId, String qrPayload, String channel, String billerCode, String billReference,
                   java.time.LocalDate requestedExecutionDate, ScheduleDto schedule) {
        /** The scanned QR payload and the bill reference are personal data; they are never printed. */
        @Override
        public String toString() {
            return "Command[paymentType=" + paymentType + ", proxyLookupId=" + proxyLookupId + ", qrPayload=" + (qrPayload == null ? null : "****")
                    + ", billReference=" + (billReference == null ? null : "****") + "]";
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Accepted(String paymentId, String status) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Case(String paymentId, String paymentType, String status, String debtorAccountId, String creditorAccountId, CreditorDto creditorAccount,
                MoneyDto instructedAmount, Remittance remittanceInformation, String reasonCode, String reasonMessage, LimitDto limit, Instant createdAt, Instant completedAt, Boolean scannedQr,
                AuthenticationDto authentication, Instant opensAt, HoldDto hold, DuplicateDto duplicate, java.time.LocalDate scheduledFor,
                OverseasViewDto overseasCreditor) {
    }

    /** The two times of a call-back hold (#304); the process shows no reason and neither does this. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record HoldDto(Instant callBackBy, Instant holdExpiresAt) {
    }

    /** The repeat warning of a pending case: the customer's own earlier payment only. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record DuplicateDto(EarlierDto earlier) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record EarlierDto(String payeeNameMasked, MoneyDto amount, Instant createdAt) {
    }

    /** What the process says the waiting customer is asked for; the reason is generic and is not passed on. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record AuthenticationDto(String kind) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LimitDto(MoneyDto daily, MoneyDto usedToday, MoneyDto remaining, Instant resetsAt, MoneyDto perPayment, MoneyDto sendable,
                    Boolean ownLimit) {
        PaymentStatus.LimitDetail toDomain() {
            return new PaymentStatus.LimitDetail(money(daily), money(usedToday), money(remaining), resetsAt, money(perPayment), money(sendable),
                    Boolean.TRUE.equals(ownLimit));
        }

        private static Money money(MoneyDto m) {
            return m == null ? null : Money.ofMinor(m.currency(), m.amountMinor());
        }
    }

    @Override
    public Started start(String tenantId, String customerId, String idempotencyKey, Start c) {
        boolean own = OWN.equals(c.type());
        boolean configuredProxy = proxyPaymentTypes.containsKey(c.type());
        boolean proxy = PAYNOW_PROXY.equals(c.type()) || SGQR.equals(c.type()) || configuredProxy;
        boolean bill = BILL.equals(c.type());
        boolean overseas = PaymentStatus.isOverseas(c.type());
        if (!own && !proxy && !bill && !overseas && !OTHER_BANK.equals(c.type())) {
            throw new Refused(422, "PAYMENT_TYPE_UNSUPPORTED", "This payment type is not supported.");
        }
        if (overseas && (c.creditor() == null || c.creditor().overseas() == null)) {
            throw new Refused(422, "VALIDATION_FAILED", "A payment abroad needs its beneficiary.");
        }
        CreditorDto other = own || proxy || bill ? null : overseas ? CreditorDto.of(c.creditor().overseas())
                : new CreditorDto(c.creditor().accountNumber(), c.creditor().bankCode(), c.creditor().name());
        Command body = new Command(own ? PaymentTypes.INTERNAL : proxy ? (configuredProxy ? proxyPaymentTypes.get(c.type()) : PROXY) : bill ? BILL_TYPE : overseas ? c.type() : OTHER_BANK, c.fromAccountId(), own ? c.toAccountId() : null, other,
                new MoneyDto(c.amount().currency().getCurrencyCode(), c.amount().minorUnits()),
                c.reference() == null || c.reference().isBlank() ? null : new Remittance(c.reference()), null, c.payeeId(),
                proxy ? c.proxyLookupId() : null, proxy ? c.qrPayload() : null, channelOfSignedInClient(),
                bill ? c.billerCode() : null, bill ? c.billReference() : null, c.requestedExecutionDate(),
                c.recurrence() == null ? null : new ScheduleDto(new RecurrenceDto(c.recurrence().frequency(), c.recurrence().interval(),
                        c.recurrence().count(), c.recurrence().endDate(), c.recurrence().businessDayRule())));
        String exchanged = exchangedToken();
        try {
            // The start call carries the exchanged token only: no service token and no on-behalf headers (ADR-0011).
            var response = client.post().uri("/process/v1/payments").headers(h -> h.setBearerAuth(exchanged))
                    .header("Idempotency-Key", idempotencyKey).body(body).retrieve().toEntity(Accepted.class);
            Accepted a = response.getBody();
            boolean replay = "true".equals(response.getHeaders().getFirst("Idempotency-Replayed"));
            return new Started(a.paymentId(), state(a.status()), replay);
        } catch (RestClientResponseException e) {
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    /**
     * The customer's own token, exchanged for a short-lived one for payment-process. Made before the call, and a failure stops it:
     * a refusal is 502 and an identity provider that is down is 503 with Retry-After. Never a fall back to the service token.
     */
    private String exchangedToken() {
        return exchangedToken(null);
    }

    private String exchangedToken(String scope) {
        try {
            return scope == null ? exchange.exchange(customerToken()) : exchange.exchange(customerToken(), scope);
        } catch (TokenExchange.Refused e) {
            throw new Refused(502, "SERVICE_UNAVAILABLE", "Payments are not available right now. Nothing was sent; try again shortly.");
        } catch (TokenExchange.Unavailable e) {
            throw new Refused(503, "SERVICE_UNAVAILABLE", "Payments are not available right now. Nothing was sent; try again shortly.",
                    exchangeRetryAfterSeconds);
        }
    }

    /**
     * The channel the customer signed in on, from the client of the verified token ({@code azp}, else {@code client_id}) and the
     * configured map. Never from the request, so a customer cannot pick the laxer cap. A client with no channel is refused: nothing is sent.
     */
    private String channelOfSignedInClient() {
        if (org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()
                instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwt) {
            String client = jwt.getToken().getClaimAsString("azp");
            if (client == null) {
                client = jwt.getToken().getClaimAsString("client_id");
            }
            String channel = client == null ? null : channelByClient.get(client);
            if (channel != null) {
                return channel;
            }
        }
        throw new Refused(403, "CHANNEL_NOT_ALLOWED", "This app is not allowed to make payments.");
    }

    /** The access token of the signed-in customer, as the resource server validated it. Only the exchange gets it. */
    private static String customerToken() {
        if (org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()
                instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken jwt) {
            return jwt.getToken().getTokenValue();
        }
        throw new TokenExchange.Refused("no_customer_token");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RequestKeyDto(String state, String paymentId) {
    }

    @Override
    public RequestKeyRead readRequestKey(String tenantId, String customerId, String requestKey) {
        try {
            RequestKeyDto r = client.get().uri("/process/v1/payments/requests/{key}", requestKey)
                    .headers(h -> tokens.apply(h, tenantId, customerId)).retrieve().body(RequestKeyDto.class);
            if (r == null || r.state() == null) {
                throw new Unavailable("payment-process answered a request key without a state", null);
            }
            RequestKeyState state;
            try {
                state = RequestKeyState.valueOf(r.state());
            } catch (IllegalArgumentException unknown) {
                throw new Unavailable("payment-process answered an unknown request key state", null);
            }
            if (state == RequestKeyState.STARTED && (r.paymentId() == null || r.paymentId().isBlank())) {
                throw new Unavailable("payment-process answered STARTED without a payment id", null);
            }
            return new RequestKeyRead(state, state == RequestKeyState.STARTED ? r.paymentId() : null);
        } catch (RestClientResponseException e) {
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    @Override
    public Optional<PaymentStatus> find(String tenantId, String customerId, String paymentId) {
        try {
            Case c = client.get().uri("/process/v1/payments/{id}", paymentId).headers(h -> tokens.apply(h, tenantId, customerId))
                    .retrieve().body(Case.class);
            return Optional.of(new PaymentStatus(c.paymentId(), state(c.status()), typeOf(c), c.debtorAccountId(), c.creditorAccountId(),
                    Money.ofMinor(c.instructedAmount().currency(), c.instructedAmount().amountMinor()),
                    c.remittanceInformation() == null ? null : c.remittanceInformation().unstructured(), c.reasonCode(), c.reasonMessage(),
                    c.limit() == null ? null : c.limit().toDomain(), c.createdAt(), c.completedAt(),
                    PaymentStatus.authKindOf(state(c.status()), c.authentication() == null ? null : c.authentication().kind()),
                    "COOLING_OFF_ACTIVE".equals(c.reasonCode()) ? c.opensAt() : null,
                    c.hold() == null || c.hold().callBackBy() == null || c.hold().holdExpiresAt() == null ? null
                            : new PaymentStatus.Hold(c.hold().callBackBy(), c.hold().holdExpiresAt()),
                    earlierOf(c), c.scheduledFor(), c.overseasCreditor() == null ? null : c.overseasCreditor().toDomain(), configuredChannelTypeOf(c)));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    /** The earlier payment of the repeat warning, only while the case is PENDING (the process shows it only then; a stale one is never passed on). */
    private static PaymentStatus.EarlierPayment earlierOf(Case c) {
        if (c.duplicate() == null || c.duplicate().earlier() == null || state(c.status()) != State.PENDING) {
            return null;
        }
        EarlierDto e = c.duplicate().earlier();
        return new PaymentStatus.EarlierPayment(e.payeeNameMasked(), Money.ofMinor(e.amount().currency(), e.amount().amountMinor()), e.createdAt());
    }

    private String configuredChannelTypeOf(Case c) {
        return types.configuredType(c.paymentType());
    }

    private String typeOf(Case c) {
        return types.channelType(c.paymentType(), Boolean.TRUE.equals(c.scannedQr()), c.creditorAccount() == null);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record StoredCreditorDto(String accountNumber, String bankCode, String proxyLookupId, String creditorRef, OverseasViewDto overseasCreditor,
                             String billerCode) {
        /** The keyed digest of a beneficiary abroad is a binding secret: never printed. */
        @Override
        public String toString() {
            return "StoredCreditorDto[bankCode=" + bankCode + ", proxyLookupId=" + proxyLookupId + "]";
        }
    }

    @Override
    public Optional<StoredCreditor> findCreditor(String tenantId, String customerId, String paymentId) {
        try {
            StoredCreditorDto c = client.get().uri("/process/v1/payments/{id}/creditor", paymentId)
                    .headers(h -> tokens.apply(h, tenantId, customerId)).retrieve().body(StoredCreditorDto.class);
            return Optional.of(new StoredCreditor(c.accountNumber(), c.bankCode(), c.proxyLookupId(), c.creditorRef(),
                    c.overseasCreditor() == null ? null : c.overseasCreditor().toDomain(), c.billerCode()));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    record StepUpBody(String stepUpToken) {
    }

    record DuplicateAnswerBody(boolean confirmed) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record HeldList(java.util.List<Case> data, java.util.List<ToConfirm> toConfirm) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ToConfirm(String paymentId, String paymentType, Boolean scannedQr, MoneyDto instructedAmount, String debtorAccountId,
                     String creditorAccountId, CreditorDto creditorAccount, String payeeNameMasked, String payeeId, Instant createdAt,
                     Instant confirmBy, String state) {
    }

    private java.util.List<HeldPayment> heldOf(java.util.List<Case> cases) {
        // A row without both times or an amount is dropped: the screen would have nothing true to say about it.
        return cases.stream()
                .filter(c -> c.hold() != null && c.hold().callBackBy() != null && c.hold().holdExpiresAt() != null && c.instructedAmount() != null)
                .map(c -> new HeldPayment(c.paymentId(), typeOf(c), c.creditorAccountId(),
                        Money.ofMinor(c.instructedAmount().currency(), c.instructedAmount().amountMinor()), c.createdAt(),
                        new PaymentStatus.Hold(c.hold().callBackBy(), c.hold().holdExpiresAt()), configuredChannelTypeOf(c)))
                .toList();
    }

    /** A row without its time or amount is dropped, for the same reason. */
    private java.util.List<PaymentToConfirm> toConfirmOf(java.util.List<ToConfirm> rows) {
        return rows.stream().filter(c -> c.confirmBy() != null && c.instructedAmount() != null)
                .map(c -> new PaymentToConfirm(c.paymentId(),
                        types.channelType(c.paymentType(), Boolean.TRUE.equals(c.scannedQr()), c.creditorAccount() == null),
                        types.configuredType(c.paymentType()), c.debtorAccountId(), c.creditorAccountId(), c.payeeNameMasked(), c.payeeId(),
                        Money.ofMinor(c.instructedAmount().currency(), c.instructedAmount().amountMinor()), c.createdAt(), c.confirmBy(),
                        c.state()))
                .toList();
    }

    @Override
    public PaymentsForCustomer listHeld(String tenantId, String customerId) {
        // The customer and tenant are read from the exchanged token by payment-process; no on-behalf header and no service token (ADR-0011).
        String exchanged = exchangedToken(heldReadScope);
        try {
            HeldList list = client.get().uri("/process/v1/payments/held").headers(h -> h.setBearerAuth(exchanged)).retrieve().body(HeldList.class);
            if (list == null) {
                return PaymentsForCustomer.NONE;
            }
            return new PaymentsForCustomer(list.data() == null ? java.util.List.of() : heldOf(list.data()),
                    list.toConfirm() == null ? java.util.List.of() : toConfirmOf(list.toConfirm()));
        } catch (RestClientResponseException e) {
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    @Override
    public void answerDuplicate(String tenantId, String customerId, String idempotencyKey, String paymentId, boolean confirmed) {
        // The customer and tenant are read from the exchanged token by payment-process; no on-behalf header and no service token (ADR-0011).
        String exchanged = exchangedToken(duplicateAnswerScope);
        try {
            client.post().uri("/process/v1/payments/{id}/duplicate-answer", paymentId).headers(h -> h.setBearerAuth(exchanged))
                    .header("Idempotency-Key", idempotencyKey).body(new DuplicateAnswerBody(confirmed)).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    @Override
    public void sendStepUpToken(String tenantId, String customerId, String idempotencyKey, String paymentId, String stepUpToken, String deviceId) {
        try {
            client.post().uri("/process/v1/payments/{id}/step-up", paymentId).headers(h -> {
                        tokens.apply(h, tenantId, customerId);
                        if (deviceId != null) {
                            h.set("X-Device-Id", deviceId); // named like the customer: from the verified token, never from the app
                        }
                    })
                    .header("Idempotency-Key", idempotencyKey).body(new StepUpBody(stepUpToken)).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            // 503 STEP_UP_UNAVAILABLE keeps its code (nothing was handed over, the same key may be repeated); other 5xx is plain unavailable.
            if (e.getStatusCode().value() == 503 && "STEP_UP_UNAVAILABLE".equals(problemCode(e))) {
                throw new Refused(503, "STEP_UP_UNAVAILABLE", "We cannot confirm it's you right now. Nothing was sent; try again shortly.", 5);
            }
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("payment-process unreachable", e);
        }
    }

    private String problemCode(RestClientResponseException e) {
        try {
            Object code = json.readValue(e.getResponseBodyAsByteArray(), Map.class).get("code");
            return code == null ? null : String.valueOf(code);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** The case status CREATED or PENDING shows as PENDING; PENDING_AUTH is kept so the app knows the customer must confirm. */
    static State state(String s) {
        return switch (s) {
            case "COMPLETED" -> State.COMPLETED;
            case "REJECTED" -> State.REJECTED;
            case "PENDING_AUTH" -> State.PENDING_AUTH;
            default -> State.PENDING;
        };
    }

    private RuntimeException refused(RestClientResponseException e) {
        HttpStatusCode status = e.getStatusCode();
        String code = codeOf(e);
        if (status.is5xxServerError()) {
            // The one outage the process tells apart: it could not read the payee's name, so it surely started nothing (#744).
            return NAME_CHECK_UNAVAILABLE.equals(code) ? new Refused(status.value(), code, "The name could not be checked.")
                    : new Unavailable("payment-process answered " + status.value(), e);
        }
        if ("PAYMENT_TYPE_INACTIVE".equals(code)) {
            code = "PAYMENT_TYPE_UNSUPPORTED";
        }
        // The upstream detail is dropped: only the code goes on, and the BFF words it.
        return new Refused(status.value(), code, "The payment was refused.");
    }

    private static final String NAME_CHECK_UNAVAILABLE = "NAME_CHECK_UNAVAILABLE";

    private String codeOf(RestClientResponseException e) {
        try {
            Map<?, ?> problem = json.readValue(e.getResponseBodyAsByteArray(), Map.class);
            if (problem.get("code") != null) {
                return String.valueOf(problem.get("code"));
            }
        } catch (RuntimeException ignored) {
            // keep the default
        }
        return "SERVICE_UNAVAILABLE";
    }
}
