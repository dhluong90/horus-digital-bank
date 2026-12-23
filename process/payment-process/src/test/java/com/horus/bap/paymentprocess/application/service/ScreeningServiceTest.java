package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway.AccountFacts;
import com.horus.bap.paymentprocess.application.port.in.ScreeningSteps;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDecision;
import com.horus.bap.paymentprocess.application.port.out.ScreeningExemptionGateway;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** #309 D4, D-110: a credit to the payer's own account is not screened; every other creditor still is. */
class ScreeningServiceTest {

    private final AtomicInteger screened = new AtomicInteger();
    private final ScreeningPort port = (tenant, key, request) -> {
        screened.incrementAndGet();
        return new ScreeningDecision(ScreeningPort.ScreeningStatus.CLEAR, "scr-1", null, 0, null, null, null);
    };

    private static final String SAVINGS = "100-200002-9";
    private static final String EVERYDAY = "100-200001-1";

    private AccountFactsGateway owner = (t, id) -> Optional.of(new AccountFacts(id, "C-1001", "SGD", "ACTIVE", "SAVINGS", List.of()));
    private boolean partyActive = true;
    private String mandate = "SINGLE";
    private String segment = "PRESTIGE";

    private CustomerGateway customers() {
        CustomerGateway c = org.mockito.Mockito.mock(CustomerGateway.class);
        org.mockito.Mockito.when(c.partyFacts(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(i -> Optional.of(new CustomerGateway.PartyFacts("C-1001", "Satish Kumar", partyActive ? "ACTIVE" : "SUSPENDED",
                        "CURRENT", segment, false, "PWA")));
        org.mockito.Mockito.when(c.accountRelationship(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenAnswer(i -> new CustomerGateway.AccountRelationship("C-1001", i.getArgument(2),
                        true, "OWNER", mandate, true));
        return c;
    }

    private String bankCode = "";
    private String paymentType = "OWN_TRANSFER";
    private final List<String> audited = new ArrayList<>();
    private boolean auditDown;
    private final ScreeningExemptionGateway audit = (tenant, key, payment, customer, debtor, creditor) -> {
        if (auditDown) {
            throw new IllegalStateException("payments down");
        }
        audited.add(key + "|" + payment + "|" + customer + "|" + debtor + "|" + creditor);
    };

    private ScreeningService.Answer screen(String creditorAccountId, String name) {
        return new ScreeningService(port, owner, customers(), audit, Set.of("EVERYDAY", "SAVINGS"), Set.of("OWN_TRANSFER", "INTERNAL_TRANSFER"))
                .screen("bank-a", "pmt_1", paymentType, EVERYDAY, creditorAccountId, bankCode, "C-1001", name, Money.ofMinor("SGD", 100));
    }

    @Test
    void theExemptionIsRecordedBeforeItIsGivenWithBothAccountsTheCustomerAndTheProductList() {
        assertThat(screen(SAVINGS, "").status()).isEqualTo("EXEMPT_OWN_ACCOUNT");
        assertThat(audited).containsExactly("screening-exempt:pmt_1|pmt_1|C-1001|" + EVERYDAY + "|" + SAVINGS);
    }

    @Test
    void whenTheAuditCannotBeWrittenTheCreditorIsScreenedInsteadOfExempted() {
        auditDown = true;
        assertThat(screen(SAVINGS, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
        assertThat(audited).isEmpty();
    }

    @Test
    void aPayAnyonePaymentTypeIsNeverExemptEvenWhenTheCreditorAccountIsHisOwn() {
        // The money of a PayNow or FAST payment goes to the payee, not to creditorAccountId
        for (String type : List.of("SG_P2P", "SG_FAST", "SG_FAST_ACCOUNT", "BILL_PAYMENT", "")) {
            screened.set(0);
            paymentType = type;
            assertThat(screen(SAVINGS, "Lim Mei Ling").status()).isEqualTo("CLEAR");
            assertThat(screened).hasValue(1);
        }
        assertThat(audited).isEmpty();
    }

    @Test
    void anInternalTransferBetweenHisOwnAccountsIsExempt() {
        paymentType = "INTERNAL_TRANSFER";
        assertThat(screen(SAVINGS, "").status()).isEqualTo("EXEMPT_OWN_ACCOUNT");
    }

    @Test
    void satishMovingS$1ToHisOwnSavingsIsExemptAndNotScreened() {
        assertThat(screen(SAVINGS, "").status()).isEqualTo("EXEMPT_OWN_ACCOUNT");
        assertThat(screened).hasValue(0);
    }

    @Test
    void aThirdPartyAccountAtTheSameBankIsStillScreened() {
        owner = (t, id) -> Optional.of(new AccountFacts(id, "C-2002", "SGD", "ACTIVE", "SAVINGS", List.of()));
        assertThat(screen("100-300001-4", "Lim Mei Ling").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void anOtherBankPaymentWithNoAccountHereIsStillScreened() {
        assertThat(screen("", "Lim Mei Ling").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void whenPaymentsCannotSayWhoOwnsTheAccountTheCreditorIsScreened() {
        owner = (t, id) -> {
            throw new IllegalStateException("payments down");
        };
        assertThat(screen(SAVINGS, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void aJointAccountIsScreenedBecauseTheHoldersCannotBeProvenIdentical() {
        mandate = "JOINT_ANY";
        assertThat(screen(SAVINGS, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void aProductNotOnThePersonalListIsScreened() {
        owner = (t, id) -> Optional.of(new AccountFacts(id, "C-1001", "SGD", "ACTIVE", "ESCROW", List.of()));
        assertThat(screen(SAVINGS, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void aCustomerWhoIsNotActiveIsScreened() {
        partyActive = false;
        assertThat(screen(SAVINGS, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    @Test
    void anAccountNumberAtAnotherBankIsNeverTakenForAnOwnAccount() {
        bankCode = "DBSSSGSG";
        assertThat(screen(SAVINGS, "Lim Mei Ling").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
    }

    /** A move from an account to itself is not a transfer between two accounts, so it is not proven own-account and is screened. */
    @Test
    void aMoveFromAnAccountToItselfIsScreenedAndNotRecorded() {
        assertThat(screen(EVERYDAY, "Satish Kumar").status()).isEqualTo("CLEAR");
        assertThat(screened).hasValue(1);
        assertThat(audited).isEmpty();
    }

    /** The customer segment does not decide the exemption; a record with no segment is still handled and stays exempt. */
    @Test
    void aCustomerRecordWithNoSegmentIsStillExemptForAPlainOwnTransfer() {
        segment = null;
        assertThat(screen(SAVINGS, "").status()).isEqualTo("EXEMPT_OWN_ACCOUNT");
        assertThat(screened).hasValue(0);
    }

    // M6 overseas: each bank identifier is its own subject; a subject that could not be screened is never hidden by a hit on another.

    private final List<String> asked = new ArrayList<>();

    private ScreeningService.Answer overseas(java.util.function.Function<String, ScreeningPort.ScreeningStatus> answerFor, java.util.Map<String, String> bank) {
        ScreeningPort p = (tenant, key, request) -> {
            asked.add(key + "=" + request.counterpartyName());
            var st = answerFor.apply(request.counterpartyName());
            if (st == null) {
                throw new IllegalStateException("screening down");
            }
            return new ScreeningDecision(st, "ref-" + request.counterpartyName().replace(' ', '-'), null, 0, null, null, null);
        };
        return new ScreeningService(p, owner, customers(), audit, Set.of(), Set.of())
                .screenOverseas("bank-a", "pmt_9", "C-1001", "Mei Lin Tan", bank, "SG", Money.ofMinor("SGD", 100));
    }

    @Test
    void everyBankIdentifierIsScreenedOnItsOwn() {
        var a = overseas(n -> ScreeningPort.ScreeningStatus.CLEAR,
                new java.util.LinkedHashMap<>(java.util.Map.of("name", "Friendly Trading Bank", "bic", "DBSSSGSG", "aba", "021000021")));
        assertThat(a.status()).isEqualTo("CLEAR");
        assertThat(asked).containsExactlyInAnyOrder("screen:pmt_9=Mei Lin Tan", "screen:pmt_9:bank:name=Friendly Trading Bank",
                "screen:pmt_9:bank:bic=DBSSSGSG", "screen:pmt_9:bank:aba=021000021");
    }

    @Test
    void aSanctionedBicBehindAFriendlyBankNameIsStillAHit() {
        var a = overseas(n -> n.equals("KPBKKPPY") ? ScreeningPort.ScreeningStatus.TRUE_HIT : ScreeningPort.ScreeningStatus.CLEAR,
                java.util.Map.of("name", "Friendly Trading Bank", "bic", "KPBKKPPY"));
        assertThat(a.status()).isEqualTo("TRUE_HIT");
        assertThat(a.screeningRef()).isEqualTo("ref-KPBKKPPY");
    }

    @Test
    void aClearingCodeThatHitsIsAPossibleHit() {
        var a = overseas(n -> n.equals("021000021") ? ScreeningPort.ScreeningStatus.POSSIBLE_HIT : ScreeningPort.ScreeningStatus.CLEAR,
                java.util.Map.of("name", "Friendly Trading Bank", "aba", "021000021"));
        assertThat(a.status()).isEqualTo("POSSIBLE_HIT");
    }

    @Test
    void aBeneficiaryThatCouldNotBeScreenedIsNotHiddenByABankPossibleHit() {
        var a = overseas(n -> n.equals("Mei Lin Tan") ? null : n.equals("DBSSSGSG") ? ScreeningPort.ScreeningStatus.POSSIBLE_HIT
                : ScreeningPort.ScreeningStatus.CLEAR, java.util.Map.of("name", "Friendly Trading Bank", "bic", "DBSSSGSG"));
        assertThat(a.status()).isEqualTo("NOT_SCREENED");
        assertThat(a.screeningRef()).isEmpty();
        assertThat(a.allRefs()).contains("ref-DBSSSGSG"); // the reference of the other check is kept for audit
    }

    @Test
    void aFailedCheckIsAskedAgainBeforeItCountsAsNotScreened() {
        var calls = new AtomicInteger();
        var a = overseas(n -> n.equals("Mei Lin Tan") && calls.incrementAndGet() == 1 ? null : ScreeningPort.ScreeningStatus.CLEAR,
                java.util.Map.of("name", "Friendly Trading Bank"));
        assertThat(a.status()).isEqualTo("CLEAR");
    }

    @Test
    void aTrueHitStillBlocksWhenAnotherSubjectCouldNotBeScreened() {
        var a = overseas(n -> n.equals("Mei Lin Tan") ? ScreeningPort.ScreeningStatus.TRUE_HIT : null, java.util.Map.of("bic", "DBSSSGSG"));
        assertThat(a.status()).isEqualTo("TRUE_HIT");
    }

    // ---- #317: a bill payment is screened by the biller's registered name; nothing is cleared on an empty name ----

    private ScreeningService.Answer bill(String billerCode, java.util.function.Function<String, Optional<com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.Biller>> lookup,
                                         List<String> asked) {
        ScreeningPort p = (tenant, key, request) -> {
            asked.add(key + "=" + request.counterpartyName());
            if (request.counterpartyName() == null || request.counterpartyName().isBlank()) {
                throw new IllegalStateException("the screening refuses a request with no counterpartyName");
            }
            return new ScreeningDecision(ScreeningPort.ScreeningStatus.CLEAR, "scr-b", null, 0, null, null, null);
        };
        var payments = org.mockito.Mockito.mock(com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.class);
        org.mockito.Mockito.when(payments.biller(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(i -> lookup.apply(i.getArgument(1)));
        return new ScreeningService(p, owner, customers(), audit, Set.of(), Set.of(), payments)
                .screenBiller("bank-a", "pmt_7", "C-1001", billerCode, Money.ofMinor("SGD", 4250));
    }

    private static com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.Biller biller(String code, String name, String status) {
        return new com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.Biller(code, name, "ONUS", null, null, ".*", status);
    }

    @Test
    void aSingtelBillIsScreenedByTheBillersRegisteredName() {
        List<String> asked = new ArrayList<>();
        var a = bill("SINGTEL", c -> Optional.of(biller(c, "Singapore Telecommunications Limited", "ACTIVE")), asked);
        assertThat(a.status()).isEqualTo("CLEAR");
        assertThat(asked).containsExactly("screen:pmt_7=Singapore Telecommunications Limited");
    }

    @Test
    void aBillerThatIsUnknownInactiveNamelessOrUnreachableIsNeverCleared() {
        List<String> asked = new ArrayList<>();
        assertThat(bill("NOPE", c -> Optional.empty(), asked).status()).isEqualTo("ERROR");
        assertThat(bill("OLD", c -> Optional.of(biller(c, "Old Biller", "SUSPENDED")), asked).status()).isEqualTo("ERROR");
        assertThat(bill("BLANK", c -> Optional.of(biller(c, " ", "ACTIVE")), asked).status()).isEqualTo("ERROR");
        assertThat(bill("DOWN", c -> {
            throw new IllegalStateException("payments down");
        }, asked).status()).isEqualTo("ERROR");
        assertThat(asked).isEmpty();
    }

    // ---- Proxy and QR payments: the channel holds only the masked name, the registered name is read from payments ----

    private final List<String> names = new ArrayList<>();
    private final ScreeningPort strictPort = (tenant, key, request) -> {
        if (request.counterpartyName() == null || request.counterpartyName().isBlank()) {
            // What the real screening service answers: 400, counterpartyName is required.
            throw new IllegalStateException("screening HTTP error status=400");
        }
        names.add(request.counterpartyName());
        return new ScreeningDecision(ScreeningPort.ScreeningStatus.CLEAR, "scr-9", null, 0, null, null, null);
    };
    private static final java.time.Instant NOW = java.time.Instant.parse("2026-12-23T04:00:00Z");

    private static PaymentsGateway.ProxyRegisteredName lookup(String tenant, String party, String status, java.time.Instant expiresAt, String name) {
        return new PaymentsGateway.ProxyRegisteredName("pxl_1", tenant, party, status, expiresAt, name);
    }

    private static PaymentsGateway.ProxyRegisteredName goodLookup(String name) {
        return lookup("bank-a", "C-1001", "CONFIRMED", NOW.plusSeconds(300), name);
    }

    private ScreeningService proxyScreening(java.util.Optional<PaymentsGateway.ProxyRegisteredName> registered, boolean lookupFails) {
        PaymentsGateway payments = org.mockito.Mockito.mock(PaymentsGateway.class);
        org.mockito.Mockito.when(payments.proxyRegisteredName("bank-a", "pxl_1")).thenAnswer(i -> {
            if (lookupFails) {
                throw new IllegalStateException("payments down");
            }
            return registered;
        });
        return new ScreeningService(strictPort, owner, customers(), audit, Set.of("EVERYDAY"), Set.of("OWN_TRANSFER"), payments,
                java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC));
    }

    private ScreeningSteps.Answer screenProxy(ScreeningService service) {
        return service.screenProxy("bank-a", "pmt_1", "C-1001", "pxl_1", Money.ofMinor("SGD", 2500));
    }

    @Test
    void aProxyPaymentSentWithAnEmptyNameReproducesTheFailClosed400() {
        // Given the old path: a proxy order has no creditor name, so "" reaches the screening, which answers 400
        var answer = proxyScreening(java.util.Optional.of(goodLookup("Tan Wei Ming")), false)
                .screen("bank-a", "pmt_1", "SG_P2P", EVERYDAY, null, "", "C-1001", "", Money.ofMinor("SGD", 2500));
        // Then it is an ERROR, which the stage rejects: the bug this change removes
        assertThat(answer.status()).isEqualTo("ERROR");
        assertThat(names).isEmpty();
    }

    @Test
    void aProxyPaymentIsScreenedOnTheRegisteredFullName() {
        var answer = screenProxy(proxyScreening(java.util.Optional.of(goodLookup("Tan Wei Ming")), false));
        assertThat(answer.status()).isEqualTo("CLEAR");
        assertThat(names).containsExactly("Tan Wei Ming"); // not "T** W** M***"
    }

    @Test
    void aProxyLookupWithNoRegisteredNameIsNameUnavailableAndNothingIsAsked() {
        assertThat(screenProxy(proxyScreening(java.util.Optional.empty(), false)).status()).isEqualTo("NAME_UNAVAILABLE");
        assertThat(screenProxy(proxyScreening(java.util.Optional.of(goodLookup("  ")), false)).status()).isEqualTo("NAME_UNAVAILABLE");
        assertThat(names).isEmpty();
    }

    @Test
    void aProxyLookupThatCannotBeReadIsAnErrorAndFailsClosed() {
        assertThat(screenProxy(proxyScreening(java.util.Optional.empty(), true)).status()).isEqualTo("ERROR");
    }

    /** #549 (An F2): a lookup of another customer must not be screened, however clean its name. */
    @Test
    void aLookupOfAnotherCustomerIsNotScreenedAndFailsClosed() {
        var other = lookup("bank-a", "C-2002", "CONFIRMED", NOW.plusSeconds(300), "Lim Mei Ling");

        assertThat(screenProxy(proxyScreening(java.util.Optional.of(other), false)).status()).isEqualTo("ERROR");
        assertThat(names).isEmpty();
    }

    @Test
    void aLookupOfAnotherTenantIsNotScreenedAndFailsClosed() {
        var other = lookup("bank-b", "C-1001", "CONFIRMED", NOW.plusSeconds(300), "Tan Wei Ming");

        assertThat(screenProxy(proxyScreening(java.util.Optional.of(other), false)).status()).isEqualTo("ERROR");
        assertThat(names).isEmpty();
    }

    @Test
    void aLookupThatIsNotConfirmedIsNotScreenedAndFailsClosed() {
        var pending = lookup("bank-a", "C-1001", "PENDING", NOW.plusSeconds(300), "Tan Wei Ming");
        var expiredState = lookup("bank-a", "C-1001", "EXPIRED", NOW.plusSeconds(300), "Tan Wei Ming");

        assertThat(screenProxy(proxyScreening(java.util.Optional.of(pending), false)).status()).isEqualTo("ERROR");
        assertThat(screenProxy(proxyScreening(java.util.Optional.of(expiredState), false)).status()).isEqualTo("ERROR");
        assertThat(names).isEmpty();
    }

    @Test
    void aLookupPastItsExpiryIsNotScreenedAndFailsClosed() {
        var stale = lookup("bank-a", "C-1001", "CONFIRMED", NOW.minusSeconds(1), "Tan Wei Ming");
        var noExpiry = lookup("bank-a", "C-1001", "CONFIRMED", null, "Tan Wei Ming");

        assertThat(screenProxy(proxyScreening(java.util.Optional.of(stale), false)).status()).isEqualTo("ERROR");
        assertThat(screenProxy(proxyScreening(java.util.Optional.of(noExpiry), false)).status()).isEqualTo("ERROR");
        assertThat(names).isEmpty();
    }

    @Test
    void theLookupTextNeverPrintsTheRegisteredName() {
        assertThat(goodLookup("Tan Wei Ming").toString()).doesNotContain("Tan Wei Ming");
    }
}
