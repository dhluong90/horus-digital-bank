package com.horus.bap.paymentsbff.adapter.out.payments;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.FastParticipant;
import com.horus.bap.paymentsbff.domain.model.OwnBankName;
import com.horus.bap.paymentsbff.domain.model.PaymentTypeStatus;
import com.horus.bap.paymentsbff.domain.model.ProxyLookup;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Calls the payments service (proxy-lookups, fast-participants) in resolve mode only. Its codes are mapped by {@link UpstreamErrors}; no retry. */
public class RestPaymentsGateway implements PaymentsGateway {

    private static final Logger LOG = LoggerFactory.getLogger(RestPaymentsGateway.class);

    private final AtomicBoolean toldNoProxyMethods = new AtomicBoolean();
    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestPaymentsGateway(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    record LookupCommand(String partyId, String method, String value, String qrPayload) {
    }

    record MoneyDto(String currency, long amountMinor) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record QrDto(String resolvedMethod, String merchantName, MoneyDto amount, String reference, boolean amountEditable) {
    }

    /** bankCode and accountNumber are deliberately not read, so they can never reach the app. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record LookupDto(String lookupId, String partyId, String method, QrDto qr, String proxyType, String proxyValue, String payeeNameMasked,
                     boolean onUs, String status, Instant expiresAt, Instant createdAt, Instant confirmedAt) {
        ProxyLookup toDomain() {
            ProxyLookup.Qr q = qr == null ? null : new ProxyLookup.Qr(qr.resolvedMethod(), qr.merchantName(),
                    qr.amount() == null ? null : Money.ofMinor(qr.amount().currency(), qr.amount().amountMinor()), qr.reference(), qr.amountEditable());
            return new ProxyLookup(lookupId, method, proxyType, proxyValue, payeeNameMasked, onUs, status, q, expiresAt, createdAt, confirmedAt,
                    partyId);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ParticipantDto(String bankCode, String bankName, String bic, String accountFormatRegex, int minLength, int maxLength, boolean active) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ParticipantList(List<ParticipantDto> data) {
    }

    @Override
    public ProxyLookup createLookup(String tenantId, String partyId, String idempotencyKey, String method, String value, String qrPayload) {
        try {
            return client.post().uri("/api/v1/proxy-lookups").headers(h -> tokens.apply(h, tenantId, partyId))
                    .header("Idempotency-Key", idempotencyKey).body(new LookupCommand(partyId, method, value, qrPayload))
                    .retrieve().body(LookupDto.class).toDomain();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public Optional<ProxyLookup> findLookup(String tenantId, String partyId, String lookupId) {
        try {
            return Optional.of(client.get().uri("/api/v1/proxy-lookups/{id}", lookupId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .retrieve().body(LookupDto.class).toDomain());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public ProxyLookup confirmLookup(String tenantId, String partyId, String idempotencyKey, String lookupId) {
        try {
            return client.post().uri("/api/v1/proxy-lookups/{id}:confirm", lookupId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .header("Idempotency-Key", idempotencyKey).retrieve().body(LookupDto.class).toDomain();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record HolderNameDto(String accountId, String holderName) {
    }

    @Override
    public OwnBankName ownBankName(String tenantId, String partyId, String accountNumber) {
        try {
            HolderNameDto d = client.get().uri("/api/v1/accounts/{id}/holder-name", accountNumber)
                    .headers(h -> tokens.apply(h, tenantId, partyId)).retrieve().body(HolderNameDto.class);
            if (d == null || d.holderName() == null || d.holderName().isBlank()) {
                throw new Unavailable("payments answered no name", null);
            }
            return new OwnBankName(d.accountId(), d.holderName());
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SubmissionView(String hubReference) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record OrderView(String partyId, SubmissionView submission) {
    }

    @Override
    public Optional<String> hubReference(String tenantId, String partyId, String paymentId) {
        try {
            OrderView o = client.get().uri("/api/v2/payment-orders/{id}", paymentId).headers(h -> tokens.apply(h, tenantId, partyId))
                    .retrieve().body(OrderView.class);
            if (o == null || !partyId.equals(o.partyId()) || o.submission() == null) {
                return Optional.empty();
            }
            return Optional.ofNullable(o.submission().hubReference()).filter(r -> !r.isBlank());
        } catch (RestClientResponseException | ResourceAccessException e) {
            return Optional.empty(); // the status is the process's; the reference is payments' detail and may be left out
        }
    }

    private record PaymentTypeRow(String paymentType, boolean available, List<String> proxyMethods) {
    }

    private record PaymentTypeList(List<PaymentTypeRow> data) {
    }

    @Override
    public java.util.Map<String, PaymentTypeStatus> listPaymentTypes(String tenantId, String partyId) {
        try {
            PaymentTypeList list = client.get().uri("/api/v2/payment-types")
                    .headers(h -> tokens.apply(h, tenantId, partyId)).retrieve().body(PaymentTypeList.class);
            java.util.Map<String, PaymentTypeStatus> out = new java.util.HashMap<>();
            list.data().forEach(t -> out.put(t.paymentType(), new PaymentTypeStatus(t.available(), t.proxyMethods())));
            // One type with no kinds takes none. No type with any means a payments from before the field (#695): PayNow stays offered.
            if (!out.isEmpty() && out.values().stream().allMatch(s -> s.proxyMethods().isEmpty()) && toldNoProxyMethods.compareAndSet(false, true)) {
                LOG.warn("payments GET /api/v2/payment-types gives no proxyMethods for any type. PayNow and QR stay offered; PayNow types added by "
                        + "configuration are not shown until payments is upgraded to a release that gives them.");
            }
            return out;
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public List<FastParticipant> listParticipants(String tenantId, String partyId, Boolean active) {
        try {
            ParticipantList list = client.get()
                    .uri(b -> b.path("/api/v1/fast-participants").queryParamIfPresent("active", Optional.ofNullable(active)).build())
                    .headers(h -> tokens.apply(h, tenantId, partyId)).retrieve().body(ParticipantList.class);
            return list.data().stream().map(p -> new FastParticipant(p.bankCode(), p.bankName(), p.bic(), p.accountFormatRegex(), p.minLength(),
                    p.maxLength(), p.active())).toList();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record BillerRow(String billerCode, String billerName, String kind, String referenceRegex, String referenceCheck) {
    }

    private record BillerRows(List<BillerRow> data) {
    }

    private record ReferenceBody(String reference) {
        /** A card number can be the reference; it is never printed. */
        @Override
        public String toString() {
            return "ReferenceBody[reference=****]";
        }
    }

    private record FigureRow(String currency, long amountMinor) {
        com.horus.bap.commons.money.Money toMoney() {
            return com.horus.bap.commons.money.Money.ofMinor(currency, amountMinor);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record FiguresRow(FigureRow statementBalance, FigureRow minimumDue, FigureRow instalment, java.time.LocalDate dueDate) {
    }

    @Override
    public List<com.horus.bap.paymentsbff.domain.model.Biller> listBillers(String tenantId, String partyId) {
        try {
            BillerRows rows = client.get().uri("/api/v1/billers").headers(h -> tokens.apply(h, tenantId, partyId)).retrieve().body(BillerRows.class);
            return rows.data().stream().map(b -> new com.horus.bap.paymentsbff.domain.model.Biller(b.billerCode(), b.billerName(),
                    b.kind() == null ? "UTILITY" : b.kind(), b.referenceRegex(), b.referenceCheck())).toList();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public void checkBillReference(String tenantId, String partyId, String billerCode, String reference) {
        try {
            client.post().uri("/api/v1/billers/{code}:check-reference", billerCode).headers(h -> tokens.apply(h, tenantId, partyId))
                    .header("Idempotency-Key", java.util.UUID.randomUUID().toString()).body(new ReferenceBody(reference)).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public Optional<com.horus.bap.paymentsbff.domain.model.BillerFigures> readBillerFigures(String tenantId, String partyId, String billerCode,
                                                                                            String reference) {
        try {
            var response = client.post().uri("/api/v1/billers/{code}:read-figures", billerCode).headers(h -> tokens.apply(h, tenantId, partyId))
                    .header("Idempotency-Key", java.util.UUID.randomUUID().toString()).body(new ReferenceBody(reference)).retrieve()
                    .toEntity(FiguresRow.class);
            FiguresRow f = response.getBody();
            if (response.getStatusCode().value() == 204 || f == null) {
                return Optional.empty();
            }
            return Optional.of(new com.horus.bap.paymentsbff.domain.model.BillerFigures(
                    f.statementBalance() == null ? null : f.statementBalance().toMoney(), f.minimumDue() == null ? null : f.minimumDue().toMoney(),
                    f.instalment() == null ? null : f.instalment().toMoney(), f.dueDate()));
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
