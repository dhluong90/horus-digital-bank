package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.CoreBillers;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerFigures;
import com.horus.bap.payments.domain.model.BillerStatus;
import com.horus.bap.payments.domain.model.SettlementMode;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@code GET /core/v1/billers} and {@code POST /core/v1/billers/{billerCode}:read-figures} of {@code core-acl}
 * (libs/adapter-sdk/api/core-acl.yaml). The biller of the processor settles at the processor's own account: it is on-us when the
 * account's bank is one of this bank's codes. The reference travels in the body, never in a URL or a log.
 */
public class RestCoreBillers implements CoreBillers {

    private final RestClient client;
    private final ServiceTokenProvider tokens;
    private final java.util.Set<String> onUsBankCodes;

    public RestCoreBillers(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                           ServiceTokenProvider tokens, java.util.Set<String> onUsBankCodes) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
        this.onUsBankCodes = onUsBankCodes;
    }

    record BillerReply(String billerCode, String billerName, String kind, String settlementAccountId, String settlementBankCode,
                       String referenceRegex, String referenceCheck) {
    }

    record BillerListReply(List<BillerReply> data) {
    }

    record MoneyReply(String currency, Long amountMinor) {
        Money toMoney() {
            return currency == null || amountMinor == null ? null : Money.ofMinor(currency, amountMinor);
        }
    }

    record FiguresReply(String billerCode, String kind, String customerId, MoneyReply statementBalance, MoneyReply minimumDue,
                        MoneyReply instalment, LocalDate dueDate) {
    }

    @Override
    public List<Biller> billers(String tenantId) {
        BillerListReply reply = call(() -> client.get().uri("/core/v1/billers")
                .headers(h -> AclClients.headers(h, tokens, tenantId, null)).retrieve().body(BillerListReply.class));
        if (reply == null || reply.data() == null) {
            throw new CoreUnavailable("core-acl answered no biller list", null);
        }
        return reply.data().stream().map(b -> new Biller(tenantId, b.billerCode(), b.billerName(),
                onUsBankCodes.contains(b.settlementBankCode()) ? SettlementMode.ONUS : SettlementMode.FAST, b.settlementAccountId(),
                b.settlementBankCode(), b.referenceRegex(), BillerStatus.ACTIVE, b.kind(), b.referenceCheck())).toList();
    }

    @Override
    public Optional<BillerFigures> figures(String tenantId, String billerCode, String reference) {
        try {
            FiguresReply f = client.post().uri("/core/v1/billers/{code}:read-figures", billerCode)
                    .headers(h -> AclClients.headers(h, tokens, tenantId, null))
                    .body(Map.of("reference", reference)).retrieve().body(FiguresReply.class);
            if (f == null) {
                throw new CoreUnavailable("core-acl answered no figures", null);
            }
            return Optional.of(new BillerFigures(f.billerCode(), f.kind(), f.customerId(),
                    f.statementBalance() == null ? null : f.statementBalance().toMoney(),
                    f.minimumDue() == null ? null : f.minimumDue().toMoney(),
                    f.instalment() == null ? null : f.instalment().toMoney(), f.dueDate()));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            if (e.getStatusCode().is5xxServerError()) {
                throw new CoreUnavailable("core-acl answered " + e.getStatusCode().value(), e);
            }
            throw e;
        } catch (ResourceAccessException e) {
            throw new CoreUnavailable("core-acl did not answer", e);
        }
    }

    private static <T> T call(java.util.function.Supplier<T> read) {
        try {
            return read.get();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is5xxServerError()) {
                throw new CoreUnavailable("core-acl answered " + e.getStatusCode().value(), e);
            }
            throw e;
        } catch (ResourceAccessException e) {
            throw new CoreUnavailable("core-acl did not answer", e);
        }
    }
}
