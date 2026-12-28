package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.OwnBankNameUseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyAnswer;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyFound;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyMissing;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyThrottled;
import com.horus.bap.payments.application.port.out.ProxyLookupBudget;
import com.horus.bap.payments.application.port.out.ProxyLookupStore;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import com.horus.bap.payments.domain.model.QrFacts;
import com.horus.bap.payments.domain.model.qr.DecodedQr;
import com.horus.bap.payments.domain.model.qr.SgqrDecoder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Stores PayNow proxy lookups and confirms each lookup at most once (W12), with the lookup controls of #364: the per-party budget,
 * the configured validity and the binding of a lookup to its party.
 */
public class ProxyLookupService implements ProxyLookupUseCase {

    private final ProxyLookupStore store;
    private final ProxyLookupBudget budget;
    private final ProxyLookupPolicy policy;
    private final PaymentHub hub;
    private final Clock clock;
    private final Supplier<String> ids;
    private final SgqrDecoder decoder = new SgqrDecoder();
    private final ZoneId businessZone;

    public ProxyLookupService(ProxyLookupStore store, ProxyLookupBudget budget, ProxyLookupPolicy policy, PaymentHub hub,
                              Clock clock, Supplier<String> ids) {
        this(store, budget, policy, hub, clock, ids, ZoneId.of("Asia/Singapore"));
    }

    public ProxyLookupService(ProxyLookupStore store, ProxyLookupBudget budget, ProxyLookupPolicy policy, PaymentHub hub,
                              Clock clock, Supplier<String> ids, ZoneId businessZone) {
        this.businessZone = businessZone;
        this.store = store;
        this.budget = budget;
        this.policy = policy;
        this.hub = hub;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    public boolean ownBank(Object bankCode) {
        return bankCode instanceof String code && policy.onUsBankCodes().stream().anyMatch(own -> own.equalsIgnoreCase(code.trim()));
    }

    @Override
    public Resolution resolve(String tenantId, String method, String value) {
        String proxyType = policy.proxyType(method).orElseThrow(PaymentMethodUnknown::new);
        return switch (askHub(tenantId, proxyType, value.trim())) {
            case ProxyFound f -> {
                Instant ours = defaultExpiry();
                Instant expiresAt = f.expiresAt().isBefore(ours) ? f.expiresAt() : ours;
                boolean onUs = f.bankCode() != null && policy.onUsBankCodes().contains(f.bankCode());
                yield new Resolution(method, proxyType, f.hubLookupId(), f.maskedName(), f.bankCode(), onUs, expiresAt, f.registeredName());
            }
            case ProxyMissing m -> throw new ProxyNotFound();
            case ProxyThrottled t -> throw new ProxyLookupRateLimited(
                t.retryAfterSeconds() != null && t.retryAfterSeconds() > 0 ? t.retryAfterSeconds() : policy.window().toSeconds());
        };
    }

    /** The hub's answer; a hub that is slow or down becomes a named failure, and nothing has been stored by then. */
    private ProxyAnswer askHub(String tenantId, String proxyType, String value) {
        try {
            return hub.lookupProxy(tenantId, proxyType, value);
        } catch (PaymentHub.HubTimeout e) {
            throw new ProxyLookupHubTimeout(e);
        } catch (PaymentHub.HubDown e) {
            throw new ProxyLookupHubUnavailable(e);
        }
    }

    @Override
    public QrResolution resolveQr(String tenantId, String method, String payload) {
        Map<String, String> resolveWith = policy.resolveWith(method).orElseThrow(PaymentMethodUnknown::new);
        DecodedQr qr = decoder.decode(payload);
        // Expired and unsupported are checked before any hub call: a refused QR never costs a directory lookup.
        if (qr.expiry() != null && clock.instant().atZone(businessZone).toLocalDate().isAfter(qr.expiry())) {
            throw new QrExpired();
        }
        String resolvingMethod = qr.proxySupported() ? resolveWith.get(qr.proxyType()) : null;
        if (resolvingMethod == null) {
            throw new QrProxyTypeUnsupported();
        }
        Resolution r = resolve(tenantId, resolvingMethod, qr.proxyValue());
        Instant expiresAt = r.expiresAt();
        if (qr.expiry() != null) {
            Instant endOfDay = qr.expiry().plusDays(1).atStartOfDay(businessZone).toInstant();
            expiresAt = endOfDay.isBefore(expiresAt) ? endOfDay : expiresAt;
        }
        Resolution capped = new Resolution(r.method(), r.proxyType(), r.hubLookupId(), r.maskedName(), r.bankCode(), r.onUs(),
            expiresAt, r.registeredName());
        QrFacts facts = new QrFacts(resolvingMethod, qr.merchantName(), qr.amount(), qr.reference());
        return new QrResolution(capped, facts, qr.proxyValue());
    }

    @Override
    public boolean qrMatches(ProxyLookup lookup, String payload) {
        DecodedQr qr = decoder.decode(payload);
        QrFacts kept = lookup.qr();
        return kept != null && qr.proxySupported() && qr.proxyValue().equals(lookup.proxyValue())
            && java.util.Objects.equals(qr.merchantName(), kept.merchantName())
            && java.util.Objects.equals(qr.amount(), kept.amount())
            && java.util.Objects.equals(qr.reference(), kept.reference());
    }

    @Override
    public void spendLookupBudget(String tenantId, String partyId) {
        Instant now = clock.instant();
        int used = budget.recordAttempt(tenantId, partyId.trim(), policy.windowStart(now));
        if (used > policy.maxLookups()) {
            throw new ProxyLookupRateLimited(policy.secondsToWindowEnd(now));
        }
        if (budget.recordAttempt(tenantId, ProxyLookupPolicy.TENANT_COUNTER, policy.windowStart(now)) > policy.tenantMaxLookups()) {
            throw new ProxyLookupRateLimited(policy.secondsToWindowEnd(now));
        }
    }

    @Override
    public void spendKnownPayeeRead(String tenantId, OwnBankNameUseCase.KnownAs knownAs) {
        Instant now = clock.instant();
        boolean plan = knownAs == OwnBankNameUseCase.KnownAs.PLAN;
        int used = budget.recordAttempt(tenantId, plan ? ProxyLookupPolicy.PLAN_COUNTER : ProxyLookupPolicy.SAVED_PAYEE_COUNTER, policy.windowStart(now));
        if (used > (plan ? policy.tenantMaxPlanReads() : policy.tenantMaxSavedPayeeReads())) {
            throw new ProxyLookupRateLimited(policy.secondsToWindowEnd(now));
        }
    }

    @Override
    public boolean spendRecheck(String tenantId, String paymentId) {
        // One row per order in the budget store, under the reserved prefix; a fixed window start means the count never resets.
        return budget.recordAttempt(tenantId, ProxyLookupPolicy.RECHECK_PREFIX + paymentId, Instant.EPOCH)
            <= policy.maxRechecksPerOrder();
    }

    @Override
    public Instant defaultExpiry() {
        return clock.instant().plus(policy.validity());
    }

    @Override
    public ProxyLookup requireUsable(String tenantId, String lookupId, String orderPartyId, boolean nameCheckRequired) {
        return requireUsable(tenantId, lookupId, orderPartyId, nameCheckRequired, nameCheckRequired);
    }

    @Override
    public ProxyLookup requireUsable(String tenantId, String lookupId, String orderPartyId, boolean nameCheckRequired,
                                     boolean confirmedRequired) {
        if (lookupId == null || lookupId.isBlank()) {
            throw new ProxyLookupMismatch();
        }
        ProxyLookup lookup = store.find(tenantId, lookupId.trim()).orElseThrow(ProxyLookupMismatch::new);
        return switch (lookup.usableFor(orderPartyId, nameCheckRequired, confirmedRequired, clock.instant())) {
            case USABLE -> lookup;
            case OTHER_PARTY -> throw new ProxyLookupMismatch();
            case NOT_A_NAME_CHECK -> throw new NameCheckRequired();
        };
    }

    @Override
    public ProxyLookup create(Create c) {
        Instant now = clock.instant();
        String lookupId = (c.lookupId() == null || c.lookupId().isBlank())
            ? "pxl_" + ids.get()
            : c.lookupId().trim();
        if (store.find(c.tenantId(), lookupId).isPresent()) {
            throw new IllegalArgumentException("A proxy lookup with this id already exists");
        }
        ProxyLookup lookup = ProxyLookup.create(
            c.tenantId(),
            lookupId,
            c.partyId(),
            c.method(),
            c.proxyType(),
            c.proxyValue(),
            c.bankCode(),
            c.accountNumber(),
            c.payeeNameMasked(),
            c.onUs(),
            c.expiresAt(),
            now,
            c.hubLookupId(),
            c.qr(),
            c.payeeNameRegistered()
        );
        store.insert(lookup);
        return lookup;
    }

    @Override
    public ProxyLookup get(String tenantId, String lookupId) {
        return store.find(tenantId, lookupId)
            .map(lookup -> lookup.withEffectiveStatus(clock.instant()))
            .orElseThrow(() -> new ProxyLookupNotFound(lookupId));
    }

    @Override
    public ProxyLookup confirm(String tenantId, String lookupId) {
        Instant now = clock.instant();
        ProxyLookup existing = store.findForUpdate(tenantId, lookupId)
            .orElseThrow(() -> new ProxyLookupNotFound(lookupId));
        if (existing.status() == ProxyLookupStatus.CONFIRMED) {
            throw new ProxyLookupAlreadyConfirmed(lookupId);
        }
        if (existing.isExpiredAt(now)) {
            throw new ProxyLookupExpired(lookupId);
        }
        ProxyLookup confirmed = existing.confirm(now);
        store.update(confirmed);
        return confirmed;
    }
}
