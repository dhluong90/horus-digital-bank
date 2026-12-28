package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.Problem;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.domain.model.LimitPosition;
import com.horus.bap.paymentprocess.domain.model.LimitRefusal;
import com.horus.bap.paymentprocess.domain.model.OverseasRefusals;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** {@code payments} Payment Order v2 over HTTP with the service token of payment-process. */
public class RestOrdersV2Gateway implements OrdersV2Gateway {

    private static final Logger log = LoggerFactory.getLogger(RestOrdersV2Gateway.class);
    private static final String BASE = "/api/v2/payment-orders";

    /** The 422 codes of payments that refuse an order at creation (QR, proxy, kill switch, freeze, block); the order does not exist then. */
    static final java.util.Set<String> PROXY_REFUSALS = java.util.Set.of("QR_AMOUNT_MISMATCH", "QR_REFERENCE_MISMATCH", "QR_EXPIRED",
            "QR_PAYLOAD_INVALID", "QR_PROXY_TYPE_UNSUPPORTED", "PROXY_LOOKUP_MISMATCH", "NAME_CHECK_REQUIRED", "PROXY_LOOKUP_EXPIRED",
            "PROXY_LOOKUP_NOT_FOUND", "PAYMENT_TYPE_SUSPENDED", "DIGITAL_PAYMENTS_FROZEN", "PAYMENT_BLOCKED",
            "SCHEDULE_NOT_ALLOWED", "EXECUTION_DATE_IN_PAST", "EXECUTION_DATE_TOO_FAR", "STANDING_INSTRUCTION_STOPPED",
            "OCCURRENCE_REPORTED_MISSED", "OCCURRENCE_MISMATCH", "APPROVAL_MISSING",
            "BILLER_REFERENCE_INVALID", "PROXY_KIND_NOT_ALLOWED");
    static final String REFUSED = "REFUSED";

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestOrdersV2Gateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.paymentsUrl(), props);
        this.tokens = tokens;
    }

    record SubmissionReply(String state, Instant submittedAt, Instant validUntil) {
    }

    record OrderReply(String paymentId, String status, Boolean hubPending, SubmissionReply submission, String reasonCode,
                      String reasonMessage, String isoReasonCode, MoneyDto projectedDailyTotal, Instant validUntil, Instant holdEndsAt,
                      MoneyDto amount) {
        Order toOrder() {
            return new Order(paymentId, status, Boolean.TRUE.equals(hubPending), submission == null ? null : submission.state(),
                    submission == null ? null : submission.submittedAt(), reasonCode, reasonMessage, isoReasonCode,
                    projectedDailyTotal == null ? null : projectedDailyTotal.toMoney(),
                    validUntil != null ? validUntil : submission == null ? null : submission.validUntil(), holdEndsAt,
                    amount == null ? null : amount.toMoney());
        }
    }

    record ReservationReply(String reservationId) {
    }

    record CounterReply(MoneyDto reservedTotal, LimitsReply limits) {
    }

    record SendCheckReply(Boolean fitsLimits, String reasonCode, MoneyDto countedToday, Instant validUntil) {
    }

    record LimitsReply(MoneyDto bankDaily, MoneyDto bankPerPayment, MoneyDto customerDaily) {
    }

    @Override
    public Order create(String tenantId, String key, NewOrder o) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("paymentId", o.paymentId());
        body.put("paymentType", o.paymentType());
        body.put("partyId", o.partyId());
        if (o.payeeId() != null) {
            body.put("payeeId", o.payeeId()); // the saved payee, so payments can apply the first-payment step-up (#294)
        }
        Map<String, Object> debtor = new LinkedHashMap<>();
        debtor.put("accountId", o.debtorAccountId());
        if (o.debtorName() != null) {
            debtor.put("name", o.debtorName());
        }
        body.put("debtorAccount", debtor);
        body.put("amount", MoneyDto.of(o.amount()));
        Map<String, Object> creditor = new LinkedHashMap<>();
        if (o.overseas() != null) {
            // An overseas beneficiary on a firm quote (M6, #334, #335): the route is the payment type's own, never the customer's; the
            // rest goes as typed, and payments checks the corridor, the quote and what the beneficiary must carry.
            creditor.put("kind", "OVERSEAS");
            creditor.put("route", o.route());
            creditor.put("country", o.overseas().country());
            creditor.put("beneficiary", o.overseas().beneficiary());
            if (!o.overseas().bank().isEmpty()) {
                creditor.put("bank", o.overseas().bank());
            }
            creditor.put("fxQuoteRef", o.overseas().quoteId());
            if (o.overseas().creditorRef() != null) {
                // The digest the step-up is bound to. Payments makes its own from what it receives and refuses the order when they differ.
                creditor.put("creditorRef", o.overseas().creditorRef());
            }
            creditor.put("creditAmount", MoneyDto.of(o.overseas().creditAmount()));
            if (o.overseas().chargeBearer() != null) {
                creditor.put("chargeBearer", o.overseas().chargeBearer());
            }
            if (o.overseas().purposeCode() != null) {
                creditor.put("purposeCode", o.overseas().purposeCode());
            }
        } else if (o.proxyLookupId() != null) {
            // A PayNow proxy or SGQR (#437): payments routes by the confirmed lookup; the method comes from the lookup, so none is sent.
            creditor.put("kind", "PROXY");
            creditor.put("proxyLookupId", o.proxyLookupId());
            if (o.qrPayload() != null) {
                creditor.put("qrPayload", o.qrPayload());
            }
        } else if (o.billerCode() != null) {
            // A biller, including the bank's own card or loan (#310): payments looks up where the money goes; no account is sent.
            creditor.put("kind", "BILLER");
            creditor.put("billerCode", o.billerCode());
            creditor.put("billReference", o.billReference());
        } else {
            creditor.put("kind", "ACCOUNT");
            creditor.put("accountNumber", o.creditorAccountNumber());
            if (o.creditorBankCode() != null && !o.creditorBankCode().isBlank()) {
                creditor.put("bankCode", o.creditorBankCode()); // absent means an account at this bank
            }
            if (o.creditorName() != null && !o.creditorName().isBlank()) {
                creditor.put("name", o.creditorName());
            }
        }
        body.put("creditor", creditor);
        if (o.remittance() != null) {
            Map<String, Object> remittance = new LinkedHashMap<>();
            remittance.put("unstructured", o.remittance());
            if (o.proxyLookupId() != null) {
                remittance.put("creditorReference", o.remittance()); // the reference a QR fixes is compared with this one
            }
            body.put("remittance", remittance);
        }
        body.put("uetr", o.uetr());
        body.put("endToEndId", o.endToEndId());
        addSchedule(body, o.schedule());
        try {
            return post(BASE, tenantId, key, body);
        } catch (RestClientResponseException e) {
            Problem p = problem(e);
            if (e.getStatusCode().value() == 422 && p != null && p.code() != null && PROXY_REFUSALS.contains(p.code())) {
                // A refusal of the order itself (the QR, its name check, or a kill switch, freeze or block, #305); nothing exists in payments, so the process ends the case REJECTED.
                return new Order(o.paymentId(), REFUSED, false, null, null, p.code(), p.code(), null, null);
            }
            if (e.getStatusCode().value() == 422 && p != null && OverseasRefusals.refuses(p.code())) {
                // The same for an overseas order (M6): the rate, the corridor or the beneficiary was refused. The customer reads fixed words.
                return new Order(o.paymentId(), REFUSED, false, null, null, p.code(), OverseasRefusals.wording(p.code()).orElse(p.code()),
                        null, null);
            }
            throw e;
        }
    }

    /** The date to pay on and the repeat, as the order contract names them; nothing is sent for a payment made now. */
    static void addSchedule(Map<String, Object> body, com.horus.bap.paymentprocess.domain.model.ScheduleSpec s) {
        if (s == null || s.isEmpty() && s.occurrence() == null) {
            return;
        }
        if (s.executionDate() != null) {
            body.put("requestedExecutionDate", s.executionDate().toString());
        }
        Map<String, Object> schedule = new LinkedHashMap<>();
        if (s.recurs()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("frequency", s.frequency());
            if (s.interval() != null) {
                r.put("interval", s.interval());
            }
            if (s.count() != null) {
                r.put("count", s.count());
            }
            if (s.endDate() != null) {
                r.put("endDate", s.endDate().toString());
            }
            if (s.businessDayRule() != null) {
                r.put("businessDayRule", s.businessDayRule());
            }
            schedule.put("recurrence", r);
        }
        if (s.standingInstructionId() != null) {
            schedule.put("standingInstructionId", s.standingInstructionId());
            schedule.put("occurrence", s.occurrence());
        }
        if (!schedule.isEmpty()) {
            body.put("schedule", schedule);
        }
    }

    @Override
    public Order get(String tenantId, String paymentId) {
        OrderReply r = HttpSupport.call("payments", () -> client.get().uri(BASE + "/{id}", paymentId)
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null)).retrieve().body(OrderReply.class));
        return require(r).toOrder();
    }

    @Override
    public Order validate(String tenantId, String key, String paymentId) {
        return post(BASE + "/" + paymentId + ":validate", tenantId, key, Map.of());
    }

    @Override
    public Order reject(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
        return post(BASE + "/" + paymentId + ":reject", tenantId, key, Map.of("reasonCode", reasonCode, "reasonMessage", reasonMessage));
    }

    @Override
    public Outcome rejectIfOpen(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
        return refusable(() -> reject(tenantId, key, paymentId, reasonCode, reasonMessage));
    }

    @Override
    public Order holdForReview(String tenantId, String key, String paymentId, String reviewCaseId, boolean waitsForDecision) {
        return post(BASE + "/" + paymentId + ":hold-for-review", tenantId, key,
                waitsForDecision ? Map.of("reviewCaseId", reviewCaseId, "waitsForDecision", true) : Map.of("reviewCaseId", reviewCaseId));
    }

    @Override
    public Order block(String tenantId, String key, String paymentId, String reasonCode, String reviewCaseId) {
        return post(BASE + "/" + paymentId + ":block", tenantId, key, Map.of("reasonCode", reasonCode, "reviewCaseId", reviewCaseId));
    }

    @Override
    public Outcome endUndecided(String tenantId, String key, String paymentId, String reasonCode) {
        return refusable(() -> post(BASE + "/" + paymentId + ":block", tenantId, key, Map.of("reasonCode", reasonCode, "onlyIfHeld", true)));
    }

    @Override
    public Outcome authorise(String tenantId, String key, String paymentId, String limitReservationId) {
        return refusable(() -> post(BASE + "/" + paymentId + ":authorise", tenantId, key,
                Map.of("limitReservationId", limitReservationId)));
    }

    @Override
    public Outcome requestAuthorisation(String tenantId, String key, String paymentId, String limitReservationId) {
        return refusable(() -> post(BASE + "/" + paymentId + ":request-authorisation", tenantId, key,
                limitReservationId == null ? null : Map.of("limitReservationId", limitReservationId)));
    }

    @Override
    public Outcome sign(String tenantId, String key, String paymentId, String stepUpToken) {
        return refusable(() -> post(BASE + "/" + paymentId + ":sign", tenantId, key, Map.of("stepUpToken", stepUpToken)));
    }

    @Override
    public Outcome expire(String tenantId, String key, String paymentId) {
        return refusable(() -> post(BASE + "/" + paymentId + ":expire", tenantId, key, null));
    }

    @Override
    public Order submitToHub(String tenantId, String key, String paymentId) {
        return post(BASE + "/" + paymentId + ":submit-to-hub", tenantId, key, null);
    }

    @Override
    public Order queryHubStatus(String tenantId, String key, String paymentId) {
        return post(BASE + "/" + paymentId + ":query-hub-status", tenantId, key, null);
    }

    @Override
    public Outcome markStatusUnknown(String tenantId, String key, String paymentId) {
        return refusable(() -> post(BASE + "/" + paymentId + ":mark-status-unknown", tenantId, key, null));
    }

    @Override
    public Reservation reserveLimit(String tenantId, String key, String partyId, String limitType, String paymentId, Money amount,
                                    Money limit, String channel) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("partyId", partyId);
        body.put("limitType", limitType);
        body.put("paymentId", paymentId);
        body.put("reservationKey", "pay:" + paymentId);
        body.put("amount", MoneyDto.of(amount));
        body.put("limit", MoneyDto.of(limit));
        if (channel != null && !channel.isBlank()) {
            body.put("channel", channel);
        }
        try {
            ReservationReply r = HttpSupport.call("payments", () -> client.post().uri("/api/v1/limit-reservations")
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key)).body(body).retrieve()
                    .body(ReservationReply.class));
            return new Reserved(require(r).reservationId());
        } catch (RestClientResponseException e) {
            Problem p = problem(e);
            if (e.getStatusCode().value() == 422 && p != null && "LIMIT_EXCEEDED".equals(p.code())) {
                return new Exceeded(p.names(LimitRefusal.PER_PAYMENT) ? LimitRefusal.PER_PAYMENT : p.code(),
                        p.detail() == null ? "Limit exceeded" : p.detail());
            }
            throw busyOr(e, p);
        }
    }

    @Override
    public Optional<LimitPosition> limitPosition(String tenantId, String partyId, String limitType, String currency, String channel) {
        try {
            CounterReply r = HttpSupport.call("payments", () -> client.get().uri(b -> {
                b.path("/api/v1/limit-counters").queryParam("partyId", "{party}").queryParam("limitType", "{type}")
                        .queryParam("currency", "{currency}");
                return channel == null || channel.isBlank() ? b.build(partyId, limitType, currency)
                        : b.queryParam("channel", "{channel}").build(partyId, limitType, currency, channel);
            }).headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null)).retrieve().body(CounterReply.class));
            if (r == null || r.reservedTotal() == null || r.limits() == null) {
                return Optional.empty(); // a payments that does not state the limits yet: unknown is not "no limit"
            }
            LimitsReply l = r.limits();
            return Optional.of(new LimitPosition(r.reservedTotal().toMoney(), money(l.bankDaily()), money(l.bankPerPayment()),
                    money(l.customerDaily())));
        } catch (DownstreamUnavailableException | RestClientException e) {
            // The payment is refused either way; only the figures are lost.
            log.warn("the limits behind a refusal could not be read from payments: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    @Override
    public Optional<SendCheck> checkBeforeSending(String tenantId, String paymentId, String limitReservationId, String channel) {
        SendCheckReply r;
        try {
            r = HttpSupport.call("payments", () -> client.get().uri(b -> {
                b.path(BASE + "/{id}/send-check").queryParam("limitReservationId", "{reservation}");
                return channel == null || channel.isBlank() ? b.build(paymentId, limitReservationId)
                        : b.queryParam("channel", "{channel}").build(paymentId, limitReservationId, channel);
            }).headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null)).retrieve().body(SendCheckReply.class));
        } catch (RestClientResponseException e) {
            Problem p = problem(e);
            if (e.getStatusCode().value() == 409 && p != null && "PAYMENT_STATE_CONFLICT".equals(p.code())) {
                return Optional.empty();
            }
            throw e;
        }
        if (r == null || r.fitsLimits() == null || r.countedToday() == null) {
            throw new DownstreamUnavailableException("payments did not say whether the payment still fits its limits", null);
        }
        return Optional.of(new SendCheck(r.fitsLimits(), r.reasonCode(), r.countedToday().toMoney(), r.validUntil()));
    }

    private static Money money(MoneyDto m) {
        return m == null ? null : m.toMoney();
    }

    @Override
    public void releaseLimit(String tenantId, String key, String reservationKey) {
        try {
            HttpSupport.call("payments", () -> client.post().uri("/api/v1/limit-reservations:release-by-key")
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key)).body(Map.of("reservationKey", reservationKey))
                    .retrieve().toBodilessEntity());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != 404) {
                throw busyOr(e, problem(e));
            }
        }
    }

    private Outcome refusable(java.util.function.Supplier<Order> call) {
        try {
            return new Done(call.get());
        } catch (RestClientResponseException e) {
            Problem p = problem(e);
            int s = e.getStatusCode().value();
            if ((s == 409 || s == 422) && p != null && p.code() != null && !p.code().startsWith("IDEMPOTENCY_")) {
                return new Refused(new Refusal(p.code(), p.detail()));
            }
            throw busyOr(e, p);
        }
    }

    private Order post(String path, String tenantId, String key, Object body) {
        try {
            OrderReply r = HttpSupport.call("payments", () -> {
                var spec = client.post().uri(path).headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key));
                if (body != null) {
                    spec = spec.body(body);
                }
                return spec.retrieve().body(OrderReply.class);
            });
            return require(r).toOrder();
        } catch (RestClientResponseException e) {
            throw busyOr(e, problem(e));
        }
    }

    /** The same request still running in payments is retried by the engine like an outage. */
    private static RuntimeException busyOr(RestClientResponseException e, Problem p) {
        if (e.getStatusCode().value() == 409 && p != null && "IDEMPOTENCY_IN_FLIGHT".equals(p.code())) {
            return new DownstreamUnavailableException("payments is busy with the same request", e);
        }
        return e;
    }

    private static <T> T require(T reply) {
        if (reply == null) {
            throw new DownstreamUnavailableException("payments returned no body", null);
        }
        return reply;
    }

    private static Problem problem(RestClientResponseException e) {
        try {
            return e.getResponseBodyAs(Problem.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
