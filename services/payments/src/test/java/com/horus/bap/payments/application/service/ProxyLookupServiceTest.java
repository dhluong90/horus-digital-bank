package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.OwnBankNameUseCase.KnownAs;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.payments.application.port.in.ProxyLookupUseCase.Create;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase.Resolution;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.ProxyLookupBudget;
import com.horus.bap.payments.application.port.out.ProxyLookupStore;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ProxyLookupServiceTest {

    /** The defaults of {@code payments.proxy-lookup}: 15 minutes validity, 10 lookups a minute. */
    static final ProxyLookupPolicy POLICY = new ProxyLookupPolicy(Duration.ofMinutes(15), 10, Duration.ofMinutes(1));

    static final class InMemoryBudget implements ProxyLookupBudget {
        private final Map<String, Instant> windows = new HashMap<>();
        private final Map<String, Integer> used = new HashMap<>();

        @Override
        public int recordAttempt(String tenantId, String partyId, Instant windowStart) {
            String key = tenantId + ":" + partyId;
            if (!windowStart.equals(windows.get(key))) {
                windows.put(key, windowStart);
                used.put(key, 0);
            }
            return used.merge(key, 1, Integer::sum);
        }
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant initial) {
            this.now = initial;
        }

        void advanceSeconds(long seconds) {
            this.now = this.now.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    static final class InMemoryProxyLookupStore implements ProxyLookupStore {
        private final Map<String, ProxyLookup> rows = new HashMap<>();

        @Override
        public void insert(ProxyLookup lookup) {
            rows.put(lookup.tenantId() + ":" + lookup.lookupId(), lookup);
        }

        @Override
        public Optional<ProxyLookup> find(String tenantId, String lookupId) {
            return Optional.ofNullable(rows.get(tenantId + ":" + lookupId));
        }

        @Override
        public Optional<ProxyLookup> findForUpdate(String tenantId, String lookupId) {
            return find(tenantId, lookupId);
        }

        @Override
        public void update(ProxyLookup lookup) {
            rows.put(lookup.tenantId() + ":" + lookup.lookupId(), lookup);
        }

        @Override
        public void renew(String tenantId, String lookupId, String hubLookupId, Instant expiresAt) {
            ProxyLookup l = find(tenantId, lookupId).orElseThrow();
            update(new ProxyLookup(l.tenantId(), l.lookupId(), l.partyId(), l.method(), l.proxyType(), l.proxyValue(), l.bankCode(),
                l.accountNumber(), l.payeeNameMasked(), l.onUs(), l.status(), expiresAt, l.createdAt(), l.confirmedAt(), hubLookupId, l.qr(),
                l.payeeNameRegistered()));
        }
    }

    @Test
    void confirmsOnceAndRefusesSecondConfirmOrExpiredLookup() {
        MutableClock clock = new MutableClock(Instant.parse("2026-11-29T01:00:00Z"));
        InMemoryProxyLookupStore store = new InMemoryProxyLookupStore();
        AtomicInteger seq = new AtomicInteger();
        ProxyLookupService service = new ProxyLookupService(store, new InMemoryBudget(), POLICY, new StubHub(), clock,
            () -> String.format("%026d", seq.incrementAndGet()));

        ProxyLookup created = service.create(new Create(
            "bank-a", null, "C-1001", null, "MOBILE", "+6591234567",
            "DBSSSGSG", "7171-998877-01", "BEN L**", false, clock.instant().plusSeconds(300), null));
        assertThat(created.status()).isEqualTo(ProxyLookupStatus.PENDING);

        ProxyLookup confirmed = service.confirm("bank-a", created.lookupId());
        assertThat(confirmed.status()).isEqualTo(ProxyLookupStatus.CONFIRMED);
        assertThat(confirmed.confirmedAt()).isEqualTo(clock.instant());

        assertThatThrownBy(() -> service.confirm("bank-a", created.lookupId()))
            .isInstanceOf(ProxyLookupAlreadyConfirmed.class);
        assertThatThrownBy(() -> service.confirm("bank-b", created.lookupId()))
            .isInstanceOf(ProxyLookupNotFound.class);

        ProxyLookup expiring = service.create(new Create(
            "bank-a", null, "C-1001", null, "UEN", "200012345A",
            "OCBCSGSG", "5012345678", "ACME PTE LTD", false, clock.instant().plusSeconds(60), null));
        clock.advanceSeconds(61);

        assertThat(service.get("bank-a", expiring.lookupId()).status()).isEqualTo(ProxyLookupStatus.EXPIRED);
        assertThatThrownBy(() -> service.confirm("bank-a", expiring.lookupId()))
            .isInstanceOf(ProxyLookupExpired.class);
    }

    private static ProxyLookupService service(MutableClock clock, InMemoryProxyLookupStore store) {
        AtomicInteger seq = new AtomicInteger();
        return new ProxyLookupService(store, new InMemoryBudget(), POLICY, new StubHub(), clock, () -> String.format("%026d", seq.incrementAndGet()));
    }

    @Test
    void theEleventhLookupOfOnePartyInAMinuteIsRefusedWithTheSecondsToWait() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:20Z"));
        ProxyLookupService service = service(clock, new InMemoryProxyLookupStore());

        for (int i = 0; i < 10; i++) {
            service.spendLookupBudget("bank-a", "C-1001");
        }
        assertThatThrownBy(() -> service.spendLookupBudget("bank-a", "C-1001"))
            .isInstanceOfSatisfying(ProxyLookupRateLimited.class, e -> assertThat(e.retryAfterSeconds()).isEqualTo(40));

        // Another party, and the same party id in another tenant, have their own budget
        service.spendLookupBudget("bank-a", "C-2002");
        service.spendLookupBudget("bank-b", "C-1001");

        // The next minute starts a new window
        clock.advanceSeconds(40);
        service.spendLookupBudget("bank-a", "C-1001");
    }

    @Test
    void aClientRotatingPartyIdsStillMeetsTheTenantWideCeiling() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:20Z"));
        ProxyLookupPolicy tenantCapped = new ProxyLookupPolicy(Duration.ofMinutes(15), 10, Duration.ofMinutes(1),
            Map.of(), java.util.Set.of(), Map.of(), 25);
        ProxyLookupService service = new ProxyLookupService(new InMemoryProxyLookupStore(), new InMemoryBudget(), tenantCapped,
            new StubHub(), clock, () -> "X");

        // 25 lookups from 25 different parties of bank-a: each is far under its own limit of 10
        for (int i = 0; i < 25; i++) {
            service.spendLookupBudget("bank-a", "C-" + i);
        }
        assertThatThrownBy(() -> service.spendLookupBudget("bank-a", "C-new"))
            .isInstanceOfSatisfying(ProxyLookupRateLimited.class, e -> assertThat(e.retryAfterSeconds()).isEqualTo(40));
        // Another tenant has its own ceiling; the next window starts afresh
        service.spendLookupBudget("bank-b", "C-0");
        clock.advanceSeconds(40);
        service.spendLookupBudget("bank-a", "C-new");
    }

    @Test
    void namesReadForKnownPayeesHaveTheirOwnTenantWideCeiling() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:20Z"));
        ProxyLookupPolicy capped = new ProxyLookupPolicy(Duration.ofMinutes(15), 10, Duration.ofMinutes(1), Map.of(), java.util.Set.of(), Map.of(),
            25, 3, 2, 1);
        ProxyLookupService service = new ProxyLookupService(new InMemoryProxyLookupStore(), new InMemoryBudget(), capped, new StubHub(), clock, () -> "X");

        service.spendKnownPayeeRead("bank-a", KnownAs.SAVED_PAYEE);
        service.spendKnownPayeeRead("bank-a", KnownAs.SAVED_PAYEE);
        assertThatThrownBy(() -> service.spendKnownPayeeRead("bank-a", KnownAs.SAVED_PAYEE))
            .isInstanceOfSatisfying(ProxyLookupRateLimited.class, e -> assertThat(e.retryAfterSeconds()).isEqualTo(40));
        // Plans are counted apart: neither uses up the other
        service.spendKnownPayeeRead("bank-a", KnownAs.PLAN);
        assertThatThrownBy(() -> service.spendKnownPayeeRead("bank-a", KnownAs.PLAN)).isInstanceOf(ProxyLookupRateLimited.class);
        // The customers' own lookups and the other tenant go on; the next window starts afresh
        service.spendLookupBudget("bank-a", "C-1001");
        service.spendKnownPayeeRead("bank-b", KnownAs.SAVED_PAYEE);
        clock.advanceSeconds(40);
        service.spendKnownPayeeRead("bank-a", KnownAs.SAVED_PAYEE);
    }

    @Test
    void anOrderMayRecheckItsPayeeUpToTheConfiguredCapAndNeverResetsWithTheWindow() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:20Z"));
        ProxyLookupService service = new ProxyLookupService(new InMemoryProxyLookupStore(), new InMemoryBudget(), POLICY,
            new StubHub(), clock, () -> "X");

        for (int i = 0; i < 3; i++) {
            assertThat(service.spendRecheck("bank-a", "PAY-1")).isTrue();
        }
        assertThat(service.spendRecheck("bank-a", "PAY-1")).isFalse();
        clock.advanceSeconds(3600);
        assertThat(service.spendRecheck("bank-a", "PAY-1")).isFalse();
        // another order and another tenant have their own count
        assertThat(service.spendRecheck("bank-a", "PAY-2")).isTrue();
        assertThat(service.spendRecheck("bank-b", "PAY-1")).isTrue();
    }

    @Test
    void aLookupMadeNowIsValidForTheConfiguredFifteenMinutes() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:00Z"));
        assertThat(service(clock, new InMemoryProxyLookupStore()).defaultExpiry()).isEqualTo(Instant.parse("2026-12-09T09:15:00Z"));
    }

    @Test
    void anOrderMayUseOnlyAConfirmedResolveModeLookupOfItsOwnParty() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:00Z"));
        InMemoryProxyLookupStore store = new InMemoryProxyLookupStore();
        ProxyLookupService service = service(clock, store);
        Instant expiry = service.defaultExpiry();

        ProxyLookup resolved = service.create(new Create("bank-a", null, "C-1001", "PAYNOW_MOBILE", "MOBILE", "+6591234567",
            "DBSSSGSG", "7171-998877-01", "TAN W** M***", false, expiry, null));
        ProxyLookup recorded = service.create(new Create("bank-a", null, "C-1001", null, "MOBILE", "+6591234567",
            "DBSSSGSG", "7171-998877-01", "TAN W** M***", false, expiry, null));

        // Not yet confirmed: no name check
        assertThatThrownBy(() -> service.requireUsable("bank-a", resolved.lookupId(), "C-1001", true))
            .isInstanceOf(NameCheckRequired.class);
        service.confirm("bank-a", resolved.lookupId());
        service.confirm("bank-a", recorded.lookupId());

        assertThat(service.requireUsable("bank-a", resolved.lookupId(), "C-1001", true).lookupId()).isEqualTo(resolved.lookupId());
        // Another party's order, another tenant, an unknown id: one answer
        assertThatThrownBy(() -> service.requireUsable("bank-a", resolved.lookupId(), "C-2002", true))
            .isInstanceOf(ProxyLookupMismatch.class);
        assertThatThrownBy(() -> service.requireUsable("bank-b", resolved.lookupId(), "C-1001", true))
            .isInstanceOf(ProxyLookupMismatch.class);
        assertThatThrownBy(() -> service.requireUsable("bank-a", "pxl_unknown", "C-1001", false))
            .isInstanceOf(ProxyLookupMismatch.class);
        // A record-mode lookup never satisfies nameCheck: REQUIRED, but may still be quoted where no name check is required
        assertThatThrownBy(() -> service.requireUsable("bank-a", recorded.lookupId(), "C-1001", true))
            .isInstanceOf(NameCheckRequired.class);
        assertThat(service.requireUsable("bank-a", recorded.lookupId(), "C-1001", false).isRecordMode()).isTrue();
        // An expired name check no longer counts
        clock.advanceSeconds(15 * 60);
        assertThatThrownBy(() -> service.requireUsable("bank-a", resolved.lookupId(), "C-1001", true))
            .isInstanceOf(NameCheckRequired.class);
    }

    @Test
    void theWindowIsAlignedSoEveryReplicaCountsIntoTheSameOne() {
        assertThat(POLICY.windowStart(Instant.parse("2026-12-09T09:00:59.900Z"))).isEqualTo(Instant.parse("2026-12-09T09:00:00Z"));
        assertThat(POLICY.secondsToWindowEnd(Instant.parse("2026-12-09T09:00:59.900Z"))).isEqualTo(1);
        assertThat(POLICY.secondsToWindowEnd(Instant.parse("2026-12-09T09:00:00Z"))).isEqualTo(60);
    }

    // ---- resolve mode (#292) -----------------------------------------------------------------------------------------

    /** A hub that answers one scripted answer and records what it was asked. */
    static final class StubHub implements PaymentHub {
        PaymentHub.ProxyAnswer answer = new PaymentHub.ProxyMissing();
        final List<String> asked = new ArrayList<>();

        @Override
        public PaymentHub.ProxyAnswer lookupProxy(String tenantId, String proxyType, String proxyValue) {
            asked.add(tenantId + " " + proxyType + " " + proxyValue);
            return answer;
        }

        @Override
        public SubmitOutcome submit(String tenantId, Instruction instruction) {
            throw new AssertionError("not used");
        }

        @Override
        public StatusAnswer status(String tenantId, String endToEndId) {
            throw new AssertionError("not used");
        }
    }

    static final ProxyLookupPolicy RESOLVING = new ProxyLookupPolicy(Duration.ofMinutes(15), 10, Duration.ofMinutes(1),
        Map.of("PAYNOW_MOBILE", "MOBILE", "PAYNOW_NRIC", "NRIC", "PAYNOW_UEN", "UEN"), Set.of("HORUSSGSG"));

    private static ProxyLookupService resolving(StubHub hub, Clock clock) {
        return new ProxyLookupService(new InMemoryProxyLookupStore(), new InMemoryBudget(), RESOLVING, hub, clock, () -> "X");
    }

    @Test
    void aResolvedProxyLivesNoLongerThanTheHubsLookupAndIsOnUsOnlyAtThisBank() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:00Z"));
        StubHub hub = new StubHub();
        ProxyLookupService service = resolving(hub, clock);

        // Tan Wei Ming's mobile at DBS; the hub's lookup lasts 10 minutes, shorter than our 15
        hub.answer = new PaymentHub.ProxyFound("HUB-PXL-1", "TAN W** M***", "DBSSSGSG", Instant.parse("2026-12-09T09:10:00Z"));
        Resolution atDbs = service.resolve("bank-a", "PAYNOW_MOBILE", " +6591234567 ");
        assertThat(atDbs).isEqualTo(new Resolution("PAYNOW_MOBILE", "MOBILE", "HUB-PXL-1", "TAN W** M***", "DBSSSGSG", false,
            Instant.parse("2026-12-09T09:10:00Z")));
        assertThat(hub.asked).containsExactly("bank-a MOBILE +6591234567");

        // ACME Pte Ltd's UEN at this bank; the hub's lookup lasts an hour, ours caps it at 15 minutes
        hub.answer = new PaymentHub.ProxyFound("HUB-PXL-2", "ACME P** L**", "HORUSSGSG", Instant.parse("2026-12-09T10:00:00Z"));
        Resolution onUs = service.resolve("bank-a", "PAYNOW_UEN", "200012345A");
        assertThat(onUs.onUs()).isTrue();
        assertThat(onUs.expiresAt()).isEqualTo(Instant.parse("2026-12-09T09:15:00Z"));
    }

    @Test
    void anUnknownMethodNeverReachesTheHubAndTheHubsAnswersMapToTheContractCodes() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:00Z"));
        StubHub hub = new StubHub();
        ProxyLookupService service = resolving(hub, clock);

        assertThatThrownBy(() -> service.resolve("bank-a", "SG_FAST_ACCOUNT", "+6591234567")).isInstanceOf(PaymentMethodUnknown.class);
        assertThat(hub.asked).isEmpty();

        hub.answer = new PaymentHub.ProxyMissing();
        assertThatThrownBy(() -> service.resolve("bank-a", "PAYNOW_MOBILE", "+6599999999")).isInstanceOf(ProxyNotFound.class);

        hub.answer = new PaymentHub.ProxyThrottled(30L);
        assertThatThrownBy(() -> service.resolve("bank-a", "PAYNOW_MOBILE", "+6591234567"))
            .isInstanceOfSatisfying(ProxyLookupRateLimited.class, e -> assertThat(e.retryAfterSeconds()).isEqualTo(30));
        hub.answer = new PaymentHub.ProxyThrottled(null);
        assertThatThrownBy(() -> service.resolve("bank-a", "PAYNOW_MOBILE", "+6591234567"))
            .isInstanceOfSatisfying(ProxyLookupRateLimited.class, e -> assertThat(e.retryAfterSeconds()).isEqualTo(60));
    }

    // ---- scan to pay (#293): five sample payloads ---------------------------------------------------------------------------

    private static final ProxyLookupPolicy QR_POLICY = new ProxyLookupPolicy(Duration.ofMinutes(15), 10, Duration.ofMinutes(1),
        Map.of("PAYNOW_MOBILE", "MOBILE", "PAYNOW_UEN", "UEN"), Set.of("HORUSSGSG"),
        Map.of("SGQR", Map.of("UEN", "PAYNOW_UEN")));

    private static String tlv(String tag, String value) {
        return tag + String.format("%02d", value.length()) + value;
    }

    private static String signed(String body) {
        String head = body + "6304";
        int crc = 0xFFFF;
        for (byte b : head.getBytes(java.nio.charset.StandardCharsets.US_ASCII)) {
            crc ^= (b & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x8000) != 0 ? (crc << 1) ^ 0x1021 : crc << 1;
                crc &= 0xFFFF;
            }
        }
        return head + String.format("%04X", crc);
    }

    private static String qr(String proxyTypeCode, String proxy, String expiry, String amount) {
        String account = tlv("00", "SG.PAYNOW") + tlv("01", proxyTypeCode) + tlv("02", proxy) + tlv("03", amount == null ? "1" : "0")
            + (expiry == null ? "" : tlv("04", expiry));
        return signed(tlv("00", "01") + tlv("01", amount == null ? "11" : "12") + tlv("26", account) + tlv("52", "0000")
            + tlv("53", "702") + (amount == null ? "" : tlv("54", amount)) + tlv("58", "SG") + tlv("59", "KOPI CORNER PTE LTD")
            + tlv("60", "Singapore") + (amount == null ? "" : tlv("62", tlv("01", "INV-2026-0042"))));
    }

    private static ProxyLookupService scanning(StubHub hub, String now) {
        return new ProxyLookupService(new InMemoryProxyLookupStore(), new InMemoryBudget(), QR_POLICY, hub,
            new MutableClock(Instant.parse(now)), () -> "X", ZoneId.of("Asia/Singapore"));
    }

    @Test
    void aStaticMerchantQrResolvesTheUenAndLeavesTheAmountToTheCustomer() {
        StubHub hub = new StubHub();
        hub.answer = new PaymentHub.ProxyFound("HUB-PXL-9", "KOPI C*****", "HORUSSGSG", Instant.parse("2026-12-09T10:00:00Z"));
        var q = scanning(hub, "2026-12-09T09:00:00Z").resolveQr("bank-a", "SGQR", qr("2", "201912345K", null, null));

        assertThat(hub.asked).containsExactly("bank-a UEN 201912345K");
        assertThat(q.resolution().method()).isEqualTo("PAYNOW_UEN");
        assertThat(q.qr().resolvedMethod()).isEqualTo("PAYNOW_UEN");
        assertThat(q.qr().amount()).isNull();
        assertThat(q.qr().amountEditable()).isTrue();
        assertThat(q.qr().merchantName()).isEqualTo("KOPI CORNER PTE LTD");
    }

    @Test
    void aDynamicQrKeepsItsAmountAndReferenceAndNeverLivesPastItsExpiryDay() {
        StubHub hub = new StubHub();
        hub.answer = new PaymentHub.ProxyFound("HUB-PXL-9", "KOPI C*****", "DBSSSGSG", Instant.parse("2026-12-09T16:00:00Z"));
        // 09 Dec 23:50 in Singapore: the QR is good until the end of 09 Dec there, 16:00 UTC
        var q = scanning(hub, "2026-12-09T15:50:00Z").resolveQr("bank-a", "SGQR", qr("2", "201912345K", "20261209", "12.50"));

        assertThat(q.qr().amount()).isEqualTo(com.horus.bap.commons.money.Money.ofMinor("SGD", 1250));
        assertThat(q.qr().amountEditable()).isFalse();
        assertThat(q.qr().reference()).isEqualTo("INV-2026-0042");
        assertThat(q.resolution().expiresAt()).isEqualTo(Instant.parse("2026-12-09T16:00:00Z"));
    }

    @Test
    void anExpiredQrIsRefusedBeforeTheHubIsAsked() {
        StubHub hub = new StubHub();
        // 10 Dec 00:05 in Singapore; the QR expired on 09 Dec
        assertThatThrownBy(() -> scanning(hub, "2026-12-09T16:05:00Z").resolveQr("bank-a", "SGQR", qr("2", "201912345K", "20261209", null)))
            .isInstanceOf(QrExpired.class);
        assertThat(hub.asked).isEmpty();
    }

    @Test
    void aBadCrcOrAMalformedPayloadIsRefusedBeforeTheHubIsAsked() {
        StubHub hub = new StubHub();
        ProxyLookupService service = scanning(hub, "2026-12-09T09:00:00Z");
        String good = qr("2", "201912345K", null, "12.50");
        String tampered = good.replace("12.50", "02.50");
        assertThatThrownBy(() -> service.resolveQr("bank-a", "SGQR", tampered))
            .isInstanceOfSatisfying(com.horus.bap.payments.domain.model.qr.QrPayloadInvalid.class,
                e -> assertThat(e.reason()).isEqualTo(com.horus.bap.payments.domain.model.qr.QrPayloadInvalid.Reason.CRC));
        assertThatThrownBy(() -> service.resolveQr("bank-a", "SGQR", "0002"))
            .isInstanceOf(com.horus.bap.payments.domain.model.qr.QrPayloadInvalid.class);
        assertThat(hub.asked).isEmpty();
    }

    @Test
    void aProxyTypeWithoutAResolveWithEntryIsUnsupportedAndNeverReachesTheHub() {
        StubHub hub = new StubHub();
        ProxyLookupService service = scanning(hub, "2026-12-09T09:00:00Z");
        // A mobile number is a valid PayNow proxy, but this profile maps only UEN
        assertThatThrownBy(() -> service.resolveQr("bank-a", "SGQR", qr("0", "+6591234567", null, null)))
            .isInstanceOf(QrProxyTypeUnsupported.class);
        // An unknown PayNow proxy type code (1 is not defined for QR)
        assertThatThrownBy(() -> service.resolveQr("bank-a", "SGQR", qr("1", "S1234567D", null, null)))
            .isInstanceOf(QrProxyTypeUnsupported.class);
        // A method that is not a QR method
        assertThatThrownBy(() -> service.resolveQr("bank-a", "PAYNOW_UEN", qr("2", "201912345K", null, null)))
            .isInstanceOf(PaymentMethodUnknown.class);
        assertThat(hub.asked).isEmpty();
    }

    @Test
    void aSlowHubIsAHubTimeoutAndADownHubIsHubUnavailableAndNothingIsStored() {
        InMemoryProxyLookupStore store = new InMemoryProxyLookupStore();
        PaymentHub hub = org.mockito.Mockito.mock(PaymentHub.class);
        ProxyLookupPolicy policy = new ProxyLookupPolicy(Duration.ofMinutes(15), 10, Duration.ofMinutes(1),
            Map.of("PAYNOW_MOBILE", "MOBILE"), Set.of());
        ProxyLookupService service = new ProxyLookupService(store, new InMemoryBudget(), policy, hub,
            new MutableClock(Instant.parse("2026-12-10T09:00:00Z")), () -> "x");

        org.mockito.Mockito.when(hub.lookupProxy("bank-a", "MOBILE", "+6591234567"))
            .thenThrow(new PaymentHub.HubTimeout("no answer", null));
        assertThatThrownBy(() -> service.resolve("bank-a", "PAYNOW_MOBILE", "+6591234567")).isInstanceOf(ProxyLookupHubTimeout.class)
            .hasMessageNotContaining("6591234567");

        org.mockito.Mockito.doThrow(new PaymentHub.HubDown("down", null)).when(hub).lookupProxy("bank-a", "MOBILE", "+6591234567");
        assertThatThrownBy(() -> service.resolve("bank-a", "PAYNOW_MOBILE", "+6591234567"))
            .isInstanceOf(ProxyLookupHubUnavailable.class);

        assertThat(store.rows).isEmpty();
    }

    @Test
    void theHubsOwnLimitIsPassedOnAsTheLookupRateLimitWithItsRetryAfter() {
        PaymentHub hub = org.mockito.Mockito.mock(PaymentHub.class);
        ProxyLookupPolicy policy = new ProxyLookupPolicy(Duration.ofMinutes(15), 10, Duration.ofMinutes(1),
            Map.of("PAYNOW_MOBILE", "MOBILE"), Set.of());
        ProxyLookupService service = new ProxyLookupService(new InMemoryProxyLookupStore(), new InMemoryBudget(), policy, hub,
            new MutableClock(Instant.parse("2026-12-10T09:00:00Z")), () -> "x");

        org.mockito.Mockito.when(hub.lookupProxy("bank-a", "MOBILE", "+6591234567")).thenReturn(new PaymentHub.ProxyThrottled(30L));
        assertThatThrownBy(() -> service.resolve("bank-a", "PAYNOW_MOBILE", "+6591234567"))
            .isInstanceOfSatisfying(ProxyLookupRateLimited.class, e -> assertThat(e.retryAfterSeconds()).isEqualTo(30));

        org.mockito.Mockito.doReturn(new PaymentHub.ProxyThrottled(null)).when(hub).lookupProxy("bank-a", "MOBILE", "+6591234567");
        assertThatThrownBy(() -> service.resolve("bank-a", "PAYNOW_MOBILE", "+6591234567"))
            .isInstanceOfSatisfying(ProxyLookupRateLimited.class, e -> assertThat(e.retryAfterSeconds()).isEqualTo(60));
    }
}
