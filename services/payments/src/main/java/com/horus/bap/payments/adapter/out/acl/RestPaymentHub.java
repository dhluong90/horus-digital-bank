package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.domain.model.v2.FxQuote;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.net.ConnectException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code payment-hub-acl} over HTTP (libs/adapter-sdk/api/payment-hub-acl.yaml). Submit carries Idempotency-Key =
 * paymentId and is never repeated by this class: a timeout or an I/O error after the request left is reported as
 * unconfirmed, and the caller resolves it by status query (D-082).
 */
public class RestPaymentHub implements PaymentHub {

    private static final Logger LOG = LoggerFactory.getLogger(RestPaymentHub.class);

    private final RestClient client;
    private final ServiceTokenProvider tokens;
    private final ObjectMapper json;

    RestPaymentHub(RestClient client, ServiceTokenProvider tokens, ObjectMapper json) {
        this.client = client;
        this.tokens = tokens;
        this.json = json;
    }

    public RestPaymentHub(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                          ServiceTokenProvider tokens, ObjectMapper json) {
        this(AclClients.client(builder, baseUrl, connectTimeout, readTimeout), tokens, json);
    }

    record Ack(String paymentId, String hubReference, String ackStatus, Instant acknowledgedAt, Boolean holdConsumedByHub) {
    }

    record ProxyReply(String lookupId, String maskedName, String bankCode, Instant expiresAt, String registeredName) {
        /** Never prints the registered name: a record's default text would put it in a log line. */
        @Override
        public String toString() {
            return "ProxyReply[lookupId=" + lookupId + ", bankCode=" + bankCode + ", expiresAt=" + expiresAt + "]";
        }
    }

    @Override
    public ProxyAnswer lookupProxy(String tenantId, String proxyType, String proxyValue) {
        try {
            ProxyReply r = client.post().uri("/hub/v1/proxy-lookups")
                    .headers(h -> AclClients.headers(h, tokens, tenantId, null))
                    .contentType(MediaType.APPLICATION_JSON).body(Map.of("proxyType", proxyType, "proxyValue", proxyValue))
                    .retrieve().body(ProxyReply.class);
            if (r == null || r.lookupId() == null || r.maskedName() == null || r.expiresAt() == null) {
                throw new HubDown("payment-hub-acl answered a proxy lookup without a lookup", null);
            }
            return new ProxyFound(r.lookupId(), r.maskedName(), r.bankCode(), r.expiresAt(),
                    r.registeredName() == null || r.registeredName().isBlank() ? null : r.registeredName().trim());
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            // 404 is "not registered"; a 422 from the hub is "registered but not name-checkable". One answer for both.
            if (status == 404 || status == 422) {
                return new ProxyMissing();
            }
            if (status == 429) {
                return new ProxyThrottled(retryAfter(e.getResponseHeaders() == null ? null
                        : e.getResponseHeaders().getFirst("Retry-After")));
            }
            if (status == 504) {
                throw new HubTimeout("payment-hub-acl timed out on a proxy lookup", null);
            }
            throw new HubDown("payment-hub-acl answered a proxy lookup with " + status, null);
        } catch (ResourceAccessException e) {
            if (isReadTimeout(e)) {
                throw new HubTimeout("payment-hub-acl did not answer a proxy lookup in time", e);
            }
            throw new HubDown("payment-hub-acl did not answer a proxy lookup", e);
        }
    }

    private static Long retryAfter(String header) {
        if (header == null || header.isBlank() || header.length() > 6 || !header.chars().allMatch(Character::isDigit)) {
            return null;
        }
        return Long.parseLong(header);
    }

    @Override
    public SubmitOutcome submit(String tenantId, Instruction i) {
        try {
            Ack ack = client.post().uri("/hub/v1/payment-orders")
                    .headers(h -> AclClients.headers(h, tokens, tenantId, i.paymentId()))
                    .contentType(MediaType.APPLICATION_JSON).body(body(i)).retrieve().body(Ack.class);
            if (ack == null || ack.ackStatus() == null) {
                return new Unconfirmed("payment-hub-acl answered without an acknowledgement");
            }
            return new Acknowledged(new HubUpdate(HubStatus.valueOf(ack.ackStatus()), ack.hubReference(), null, null,
                    ack.acknowledgedAt(), null, ack.holdConsumedByHub()));
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            JsonNode problem = problem(e);
            return switch (status) {
                case 422, 400 -> new Refused(text(problem, "reasonCode", status == 400 ? "TECHNICAL_PROBLEM" : text(problem, "code", "HUB_REJECTED")),
                        text(problem, "detail", "The payment hub refused the order."), text(problem, "isoReasonCode", null),
                        text(problem, "hubReference", null));
                // Only the ACL's own HUB_UNAVAILABLE proves nothing left; a 503 from a proxy or ingress in front of it
                // does not, so the outcome stays unknown and is resolved by status query.
                case 503 -> "HUB_UNAVAILABLE".equals(text(problem, "code", null))
                        ? new Unavailable(text(problem, "detail", "payment hub unavailable"))
                        : new Unconfirmed("payment-hub-acl answered 503 without HUB_UNAVAILABLE");
                default -> new Unconfirmed("payment-hub-acl answered " + status);
            };
        } catch (ResourceAccessException e) {
            if (e.getCause() instanceof ConnectException) {
                return new Unavailable("payment-hub-acl is not reachable");
            }
            LOG.warn("submit of {} has no answer; resolving by status query: {}", i.paymentId(), e.toString());
            return new Unconfirmed(e.getMessage());
        }
    }

    /**
     * One query, no idempotency key and no retry: the ACL answers within its own budget and a new quote is a new call. A 422 is a
     * refusal to quote (no pair, over the corridor's cap); the code is the hub's own problem code.
     */
    @Override
    public QuoteOutcome requestFxQuote(String tenantId, QuoteRequest r) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("serviceLevel", r.serviceLevel());
        body.put("amount", Map.of("currency", r.amount().currency().getCurrencyCode(), "amountMinor", r.amount().minorUnits()));
        body.put("debitCurrency", r.debitCurrency());
        body.put("customerId", r.customerId());
        body.put("debtorAccountId", r.debtorAccountId());
        try {
            JsonNode q = client.post().uri("/hub/v1/fx-quotes").headers(h -> AclClients.headers(h, tokens, tenantId, null))
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
            return new Quoted(quote(q));
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            JsonNode problem = problem(e);
            if (status == 422 || status == 400) {
                return new QuoteRefused(text(problem, "code", status == 400 ? "VALIDATION_FAILED" : "HUB_REJECTED"),
                        text(problem, "detail", "The payment hub did not give a quote."));
            }
            if (status == 504) {
                throw new HubTimeout("payment-hub-acl timed out on a quote", null);
            }
            throw new HubDown("payment-hub-acl answered a quote with " + status, e);
        } catch (ResourceAccessException e) {
            if (isReadTimeout(e)) {
                throw new HubTimeout("payment-hub-acl did not answer a quote in time", e);
            }
            throw new HubDown("payment-hub-acl did not answer a quote", e);
        } catch (RuntimeException e) {
            if (e instanceof HubDown) {
                throw e;
            }
            throw new HubDown("payment-hub-acl answered a quote that could not be read", e);
        }
    }

    private static HubQuote quote(JsonNode q) {
        if (q == null || q.path("quoteId").asString("").isBlank()) {
            throw new HubDown("payment-hub-acl answered a quote without an id", null);
        }
        List<FxQuote.FeeOption> options = new ArrayList<>();
        for (JsonNode o : q.path("feeOptions")) {
            options.add(new FxQuote.FeeOption(o.path("chargeBearer").asString(), money(o.path("fee")), money(o.path("total")),
                    o.path("estimate").asBoolean(false)));
        }
        JsonNode d = q.path("displayRate");
        FxQuote.DisplayRate display = d.isMissingNode() || d.isNull() ? null
                : new FxQuote.DisplayRate(d.path("baseCurrency").asString(), d.path("quoteCurrency").asString(), d.path("value").asString());
        return new HubQuote(q.path("quoteId").asString(), q.path("serviceLevel").asString(), money(q.path("amount")),
                q.path("rate").path("value").asString(), money(q.path("convertedAmount")), options, display,
                Instant.parse(q.path("quotedAt").asString()), Instant.parse(q.path("expiresAt").asString()));
    }

    private static Money money(JsonNode m) {
        return Money.ofMinor(m.path("currency").asString(), m.path("amountMinor").asLong());
    }

    @Override
    public StatusAnswer status(String tenantId, String endToEndId) {
        try {
            JsonNode s = client.get().uri("/hub/v1/payment-orders/{endToEndId}", endToEndId)
                    .headers(h -> AclClients.headers(h, tokens, tenantId, null)).retrieve().body(JsonNode.class);
            if (s == null) {
                throw new HubDown("payment-hub-acl answered without a status", null);
            }
            HubUpdate u = new HubUpdate(HubStatus.valueOf(s.path("hubStatus").asString()), text(s, "hubReference", null),
                    text(s, "reasonCode", null), text(s, "isoReasonCode", null),
                    s.hasNonNull("statusAt") ? Instant.parse(s.get("statusAt").asString()) : null,
                    s.hasNonNull("hubSequence") ? s.get("hubSequence").asLong() : null,
                    s.hasNonNull("holdConsumedByHub") ? s.get("holdConsumedByHub").asBoolean() : null);
            return new StatusAnswer(u, s.path("final").asBoolean(false), s.path("submissionSeen").asBoolean(false));
        } catch (RestClientResponseException e) {
            throw new HubDown("payment-hub-acl answered " + e.getStatusCode().value(), e);
        } catch (ResourceAccessException e) {
            throw new HubDown("payment-hub-acl did not answer", e);
        }
    }

    private static Map<String, Object> body(Instruction i) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("paymentId", i.paymentId());
        b.put("endToEndId", i.endToEndId());
        b.put("uetr", i.uetr());
        b.put("serviceLevel", i.serviceLevel());
        b.put("amount", Map.of("currency", i.amount().currency().getCurrencyCode(), "amountMinor", i.amount().minorUnits()));
        if (i.requestedExecutionDate() != null) {
            b.put("requestedExecutionDate", i.requestedExecutionDate().toString());
        }
        b.put("validUntil", i.validUntil().toString());
        Map<String, Object> debtor = new LinkedHashMap<>();
        debtor.put("accountId", i.debtorAccountId());
        if (i.debtorName() != null) {
            debtor.put("name", i.debtorName());
        }
        PaymentHub.Overseas xb = i.overseas();
        if (xb != null) {
            debtor.put("customerId", xb.customerId()); // the quote is bound to this customer
            b.put("fxQuoteId", xb.fxQuoteId());
            if (xb.purposeCode() != null) {
                b.put("purposeCode", xb.purposeCode());
            }
        }
        b.put("debtor", debtor);
        Map<String, Object> creditor = new LinkedHashMap<>();
        creditor.put("kind", xb != null && xb.iban() != null ? "IBAN" : i.creditorKind());
        if (xb != null) {
            if (xb.chargeBearer() != null) {
                creditor.put("chargeBearer", xb.chargeBearer());
            }
            if (xb.address() != null && !xb.address().isEmpty()) {
                creditor.put("address", xb.address());
            }
        }
        if (xb != null && xb.iban() != null) {
            creditor.put("iban", xb.iban());
            if (xb.bic() != null) {
                creditor.put("bic", xb.bic());
            }
        } else if ("PROXY".equals(i.creditorKind())) {
            creditor.put("proxyLookupId", i.proxyLookupId());
        } else {
            creditor.put("accountId", i.creditorAccountNumber());
            if (i.creditorBankCode() != null) {
                creditor.put("bankCode", i.creditorBankCode());
            }
        }
        if (i.creditorName() != null) {
            creditor.put("name", i.creditorName());
        }
        b.put("creditor", creditor);
        if (i.remittance() != null) {
            b.put("remittanceInformation", i.remittance());
        }
        if (i.holdReference() != null) {
            b.put("holdReference", i.holdReference());
        }
        return b;
    }

    private JsonNode problem(RestClientResponseException e) {
        try {
            return json.readTree(e.getResponseBodyAsString());
        } catch (RuntimeException ignored) {
            return json.createObjectNode();
        }
    }

    private static String text(JsonNode node, String field, String fallback) {
        JsonNode v = node == null ? null : node.get(field);
        return v == null || v.isNull() || v.asString().isBlank() ? fallback : v.asString();
    }

    /** A read timeout (connected, no answer in time); a refused or timed-out connect is "unavailable". */
    private static boolean isReadTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.http.HttpConnectTimeoutException) {
                return false;
            }
            if (t instanceof java.net.SocketTimeoutException || t instanceof java.net.http.HttpTimeoutException) {
                return t.getMessage() == null || !t.getMessage().toLowerCase(java.util.Locale.ROOT).startsWith("connect");
            }
        }
        return false;
    }
}
