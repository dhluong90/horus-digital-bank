package com.horus.bap.paymenthubacl.adapter.out.simulated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.application.port.in.HubInbound;
import com.horus.bap.paymenthubacl.application.port.in.HubSimulatorControl.Script;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Acknowledged;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyQuery;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyRegistrationRequest;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.ProxyResolved;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Rejected;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.SubmitOutcome;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend.Unavailable;
import com.horus.bap.paymenthubacl.domain.model.HubMessage;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.RecallAnswer;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The simulated hub and the simulated core share one balance (#348). The core here is an in-memory stand-in for the core
 * simulator's control API that, like it, books each reference once; the HTTP side is {@link RestSimulatedCoreLinkTest}.
 * Satish's account 100-200001-1 holds SGD 5,000.00, as in the demo core's seed.
 */
class SharedBalanceTest {

    static final String TENANT = "bank-a";
    static final String SATISH = "100-200001-1";
    static final String SAVINGS = "100-200002-9";
    static final String CARD_COLLECTION = "100-900001-0"; // where the OWN-CARD biller is settled
    /** Rohan's SGD account at this bank, where his PayNow mobile +6591230001 is registered. */
    static final String ROHAN = "100-300001-5";
    static final String ROHAN_MOBILE = "+6591230001";
    /** Rohan's USD account at this bank. */
    static final String ROHAN_USD = "100-300002-3";
    static final Duration WAIT = Duration.ofSeconds(5);

    final Books books = new Books();
    final List<HubMessage> pushed = new CopyOnWriteArrayList<>();
    final SimulatedHub hub = new SimulatedHub(props(), inbound(), Clock.systemUTC(), books);

    @AfterEach
    void stop() {
        hub.close();
    }

    static SimulatedHubProperties props() {
        return new SimulatedHubProperties(false, null, null, null, Duration.ofMillis(20), Duration.ofMillis(200),
                Duration.ofMillis(20), null, null, null, null, new SimulatedHubProperties.CoreLink(true, "http://core", null, null, null, null), null, null);
    }

    java.util.function.Supplier<HubInbound> inbound() {
        HubInbound in = new HubInbound() {
            @Override
            public boolean receive(String tenantId, HubMessage message) {
                pushed.add(message);
                return true;
            }

            @Override
            public boolean receive(String tenantId, RecallAnswer answer) {
                return true;
            }

            @Override
            public boolean receive(String tenantId, com.horus.bap.paymenthubacl.domain.model.MandateNotice notice) {
                return true;
            }

            @Override
            public boolean receive(String tenantId, com.horus.bap.paymenthubacl.domain.model.CreditAdvice advice) {
                return true;
            }

            @Override
            public boolean receive(String tenantId, com.horus.bap.paymenthubacl.domain.model.TrackingUpdate update) {
                return true;
            }
        };
        return () -> in;
    }

    static PaymentInstruction pay(String e2e, long minor, String holdReference) {
        return new PaymentInstruction("pmt_" + e2e, e2e, null, ServiceLevel.INSTANT, Money.ofMinor("SGD", minor), null,
                Instant.now().plusSeconds(30), SATISH, "Satish Kumar",
                new PaymentInstruction.Creditor("ACCOUNT", "200-100777-3", "DBSSSGSG", null, null, null, "Tan Mei Ling"),
                "Dinner", null, holdReference);
    }

    /** Satish moves money from Everyday to his own Savings: an account at this bank, so the creditor names no other bank. */
    static PaymentInstruction ownTransfer(String e2e, long minor, String toAccount, String bankCode) {
        return new PaymentInstruction("pmt_" + e2e, e2e, null, ServiceLevel.INSTANT, Money.ofMinor("SGD", minor), null,
                Instant.now().plusSeconds(30), SATISH, "Satish Kumar",
                new PaymentInstruction.Creditor("ACCOUNT", toAccount, bankCode, null, null, null, null), null, null, null);
    }

    /** Rohan registers his mobile through this bank on {@code account}; Satish's app then looks it up and confirms Rohan's masked name. */
    String paynowLookup(String account) {
        hub.registerProxy(TENANT, new ProxyRegistrationRequest("MOBILE", ROHAN_MOBILE, "C-ROHAN", account, "Rohan Nair"));
        return ((ProxyResolved) hub.lookupProxy(TENANT, new ProxyQuery("MOBILE", ROHAN_MOBILE, null))).lookupId();
    }

    /** Satish pays a PayNow proxy: the hub is told only the lookup id the payer confirmed. */
    static PaymentInstruction paynow(String e2e, long minor, String lookupId) {
        return new PaymentInstruction("pmt_" + e2e, e2e, null, ServiceLevel.INSTANT, Money.ofMinor("SGD", minor), null,
                Instant.now().plusSeconds(30), SATISH, "Satish Kumar",
                new PaymentInstruction.Creditor("PROXY", null, null, null, null, lookupId, "R**** N***"), "Lunch", null, null);
    }

    long booksTotal() {
        return books.balanceMinor + books.savingsMinor + books.rohanMinor + books.cardCollectionMinor;
    }

    void script(String e2e, String scenario, List<String> sequence) {
        hub.script(TENANT, new Script(e2e, scenario, null, Duration.ofMillis(20), sequence, null));
    }

    boolean pushedStatus(String e2e, HubStatus status) {
        return pushed.stream().anyMatch(m -> m.endToEndId().equals(e2e) && m.status() == status);
    }

    @Test
    void aTransferAboveTheAvailableBalanceIsRefusedWithAm04AndNothingIsBooked() {
        books.earmarkedMinor = 100_000; // SGD 1,000.00 held or locked: available SGD 4,000.00
        SubmitOutcome out = hub.submit(TENANT, pay("E2E-REFUSE-1", 450_000, null));

        assertThat(out).isEqualTo(new Rejected("AM04", null));
        assertThat(hub.status(TENANT, "E2E-REFUSE-1")).isEmpty();
        assertThat(hub.submit(TENANT, pay("E2E-REFUSE-2", 400_000, null))).isInstanceOf(Acknowledged.class);
    }

    @Test
    void aBlockedAccountIsRefusedWithAc06AndAnUnreachableCoreAnswersUnavailable() {
        books.status = "RESTRICTED";
        assertThat(hub.submit(TENANT, pay("E2E-BLOCK-1", 12_000, null))).isEqualTo(new Rejected("AC06", null));
        books.status = "ACTIVE";
        books.reachable = false;
        assertThat(hub.submit(TENANT, pay("E2E-DOWN-1", 12_000, null))).isInstanceOf(Unavailable.class);
    }

    @Test
    void aSettledPaymentDebitsTheCoreOnceEvenWhenEveryStatusIsSentTwice() {
        script("E2E-DUP-1", "DUPLICATE_STATUS", null);
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, pay("E2E-DUP-1", 12_000, null));

        await().atMost(WAIT).until(() -> pushed.stream().filter(m -> m.status() == HubStatus.ACSC).count() == 2);
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 12000");
        assertThat(books.balanceMinor).isEqualTo(488_000);
    }

    @Test
    void aSecondSettledStatusAfterTheFirstNeverDebitsAgain() {
        script("E2E-TWICE-1", "SETTLE", List.of("ACCP", "ACSC", "ACSC"));
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, pay("E2E-TWICE-1", 12_000, null));

        await().atMost(WAIT).until(() -> pushed.stream().filter(m -> m.status() == HubStatus.ACSC).count() == 2);
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 12000");
    }

    @Test
    void aReturnAfterSettlementCreditsTheMoneyBackOnce() {
        script("E2E-RTN-1", "RETURN_AFTER_SETTLEMENT", null);
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, pay("E2E-RTN-1", 12_000, null));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-RTN-1", HubStatus.RETURNED));
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 12000",
                "CREDIT RTN-" + ack.hubReference() + " 12000");
        assertThat(books.balanceMinor).isEqualTo(500_000);
    }

    /** #275: SGD 50.00 arrives for Satish; the core is credited once and the ACL is told once, even if the hub repeats the message. */
    @Test
    void anIncomingCreditBooksTheCoreOnceAndIsAdvisedOnce() {
        var advised = new CopyOnWriteArrayList<com.horus.bap.paymenthubacl.domain.model.CreditAdvice>();
        SimulatedHub h = new SimulatedHub(props(), () -> new HubInbound() {
            @Override
            public boolean receive(String tenantId, HubMessage message) {
                return true;
            }

            @Override
            public boolean receive(String tenantId, RecallAnswer answer) {
                return true;
            }

            @Override
            public boolean receive(String tenantId, com.horus.bap.paymenthubacl.domain.model.MandateNotice notice) {
                return true;
            }

            @Override
            public boolean receive(String tenantId, com.horus.bap.paymenthubacl.domain.model.CreditAdvice advice) {
                advised.add(advice);
                return true;
            }

            @Override
            public boolean receive(String tenantId, com.horus.bap.paymenthubacl.domain.model.TrackingUpdate update) {
                return true;
            }
        }, Clock.systemUTC(), books);
        try {
            var credit = new com.horus.bap.paymenthubacl.application.port.in.HubSimulatorControl.Credit("msg-in-1", SATISH,
                    Money.ofMinor("SGD", 5_000), "T** W** M***", "INSTANT");
            assertThat(h.creditAccount(TENANT, credit)).isEqualTo("msg-in-1");
            h.creditAccount(TENANT, credit);

            assertThat(books.calls).containsExactly("CREDIT CR-msg-in-1 5000");
            assertThat(books.balanceMinor).isEqualTo(505_000);
            assertThat(advised).hasSize(2); // the ACL's inbox drops the repeat; the hub did send it twice
            assertThat(advised.get(0).hubReference()).isEqualTo("CR-msg-in-1");
            assertThat(advised.get(0).accountId()).isEqualTo(SATISH);
        } finally {
            h.close();
        }
    }

    /** #591, AT-01: S$100.00 from Everyday to Savings. Both legs are booked under the hub reference, and the books balance. */
    @Test
    void anOwnTransferDebitsEverydayAndCreditsSavingsUnderOneReference() {
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, ownTransfer("E2E-OWN-1", 10_000, SAVINGS, null));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-OWN-1", HubStatus.ACSC));
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 10000",
                "CREDIT " + ack.hubReference() + " 10000 on " + SAVINGS);
        assertThat(books.balanceMinor).isEqualTo(490_000);
        assertThat(books.savingsMinor).isEqualTo(1_010_000);
        assertThat(books.balanceMinor + books.savingsMinor).isEqualTo(500_000 + 1_000_000); // nothing left the bank
    }

    @Test
    void aTransferToAnAccountAtThisBankByItsOwnCodeIsCreditedToo() {
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, ownTransfer("E2E-OWN-2", 2_500, SAVINGS, "horussgsg"));

        await().atMost(WAIT).until(() -> books.calls.size() == 2);
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 2500",
                "CREDIT " + ack.hubReference() + " 2500 on " + SAVINGS);
    }

    /** #622: Satish repays SGD 25.00 on his own card, a biller settled at this bank. The card collection account gets the money. */
    @Test
    void aCardRepaymentDebitsTheCustomerAndCreditsTheCardCollectionAccount() {
        long before = booksTotal();
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, ownTransfer("E2E-CARD-1", 2_500, CARD_COLLECTION, null));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-CARD-1", HubStatus.ACSC));
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 2500",
                "CREDIT " + ack.hubReference() + " 2500 on " + CARD_COLLECTION);
        assertThat(books.balanceMinor).isEqualTo(497_500);
        assertThat(books.cardCollectionMinor).isEqualTo(2_500);
        assertThat(booksTotal()).isEqualTo(before); // nothing left the bank
    }

    @Test
    void aReturnedCardRepaymentTakesTheMoneyBackFromTheCardCollectionAccount() {
        script("E2E-CARD-2", "RETURN_AFTER_SETTLEMENT", null);
        hub.submit(TENANT, ownTransfer("E2E-CARD-2", 2_500, CARD_COLLECTION, null));

        await().atMost(WAIT).until(() -> books.calls.size() == 4);
        assertThat(books.balanceMinor).isEqualTo(500_000);
        assertThat(books.cardCollectionMinor).isZero();
    }

    @Test
    void anOwnTransferToAnAccountTheCoreDoesNotKnowIsRefusedWithAc01AndNothingIsBooked() {
        SubmitOutcome out = hub.submit(TENANT, ownTransfer("E2E-OWN-3", 10_000, "100-999999-9", null));

        assertThat(out).isEqualTo(new Rejected("AC01", null));
        assertThat(hub.status(TENANT, "E2E-OWN-3")).isEmpty();
        assertThat(books.calls).isEmpty();
    }

    @Test
    void aFailedCreditLegIsRetriedUntilBothLegsAreBookedOnce() {
        books.failCreditNext = 2;
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, ownTransfer("E2E-OWN-4", 10_000, SAVINGS, null));

        await().atMost(WAIT).until(() -> books.calls.size() == 2);
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 10000",
                "CREDIT " + ack.hubReference() + " 10000 on " + SAVINGS);
        assertThat(books.balanceMinor + books.savingsMinor).isEqualTo(1_500_000);
    }

    @Test
    void aReturnedOwnTransferTakesTheMoneyBackFromSavings() {
        script("E2E-OWN-5", "RETURN_AFTER_SETTLEMENT", null);
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, ownTransfer("E2E-OWN-5", 10_000, SAVINGS, null));

        await().atMost(WAIT).until(() -> books.calls.size() == 4);
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 10000",
                "CREDIT " + ack.hubReference() + " 10000 on " + SAVINGS,
                "DEBIT RTN-" + ack.hubReference() + " 10000 on " + SAVINGS,
                "CREDIT RTN-" + ack.hubReference() + " 10000");
        assertThat(books.balanceMinor).isEqualTo(500_000);
        assertThat(books.savingsMinor).isEqualTo(1_000_000);
    }

    @Test
    void aPaymentToAnotherBankBooksOnlyTheDebit() {
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, pay("E2E-OTHER-1", 12_000, null));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-OTHER-1", HubStatus.ACSC));
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 12000");
        assertThat(books.savingsMinor).isEqualTo(1_000_000);
    }

    @Test
    void aRejectedPaymentIsNeverBooked() {
        script("E2E-RJCT-1", "REJECT_AFTER_ACCEPT", null);
        hub.submit(TENANT, pay("E2E-RJCT-1", 12_000, null));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-RJCT-1", HubStatus.RJCT));
        assertThat(books.calls).isEmpty();
    }

    @Test
    void aChannelHoldCoversTheFundsCheckAndTheSettledDebitConsumesIt() {
        books.earmarkedMinor = 500_000; // the channel hold took all of it; the hub does not check again (pattern B)
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, pay("E2E-HOLD-1", 12_000, "HLD-000001"));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-HOLD-1", HubStatus.ACSC));
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 12000 hold HLD-000001");
    }

    @Test
    void aFailedBookingIsRetriedAndStillBooksOnce() {
        books.failNext = 2;
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, pay("E2E-RETRY-1", 12_000, null));

        await().atMost(WAIT).until(() -> books.calls.size() == 1);
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 12000");
    }

    /** #602: S$25.00 by PayNow to Rohan's mobile, registered at this bank. Both legs are booked under the hub reference. */
    @Test
    void aPayNowPaymentToAProxyAtThisBankDebitsThePayerAndCreditsThePayee() {
        String lookup = paynowLookup(ROHAN);
        long before = booksTotal();
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, paynow("E2E-PN-1", 2_500, lookup));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-PN-1", HubStatus.ACSC));
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 2500",
                "CREDIT " + ack.hubReference() + " 2500 on " + ROHAN);
        assertThat(books.balanceMinor).isEqualTo(497_500);
        assertThat(books.rohanMinor).isEqualTo(202_500);
        assertThat(booksTotal()).isEqualTo(before); // nothing left the bank
    }

    /** #701: the number moves to an account at another bank after the lookup; the lookup id still pays the account it was resolved to. */
    @Test
    void aLookupPaysTheAccountItWasResolvedToAlsoAfterTheNumberMoved() {
        String lookup = paynowLookup(ROHAN);
        hub.setProxy(TENANT, "MOBILE", ROHAN_MOBILE, "L** M** L***", "DBSSSGSG", null);
        ProxyResolved now = (ProxyResolved) hub.lookupProxy(TENANT, new ProxyQuery("MOBILE", ROHAN_MOBILE, null));
        assertThat(now.bankCode()).isEqualTo("DBSSSGSG");
        assertThat(now.lookupId()).isNotEqualTo(lookup);

        Acknowledged ack = (Acknowledged) hub.submit(TENANT, paynow("E2E-PN-5", 2_500, lookup));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-PN-5", HubStatus.ACSC));
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 2500",
                "CREDIT " + ack.hubReference() + " 2500 on " + ROHAN);
    }

    @Test
    void aReplayedPayNowSubmissionBooksNothingTwice() {
        String lookup = paynowLookup(ROHAN);
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, paynow("E2E-PN-2", 2_500, lookup));
        assertThat(hub.submit(TENANT, paynow("E2E-PN-2", 2_500, lookup))).isEqualTo(ack);

        await().atMost(WAIT).until(() -> pushedStatus("E2E-PN-2", HubStatus.ACSC));
        assertThat(books.calls).hasSize(2);
        assertThat(booksTotal()).isEqualTo(500_000 + 1_000_000 + 200_000);
    }

    @Test
    void aReturnedPayNowPaymentReversesBothLegs() {
        String lookup = paynowLookup(ROHAN);
        script("E2E-PN-3", "RETURN_AFTER_SETTLEMENT", null);
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, paynow("E2E-PN-3", 2_500, lookup));

        await().atMost(WAIT).until(() -> books.calls.size() == 4);
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 2500",
                "CREDIT " + ack.hubReference() + " 2500 on " + ROHAN,
                "DEBIT RTN-" + ack.hubReference() + " 2500 on " + ROHAN,
                "CREDIT RTN-" + ack.hubReference() + " 2500");
        assertThat(books.balanceMinor).isEqualTo(500_000);
        assertThat(books.rohanMinor).isEqualTo(200_000);
    }

    @Test
    void aPayNowPaymentToAProxyAtAnotherBankBooksOnlyTheDebit() {
        hub.setProxy(TENANT, "MOBILE", "+6591112222", "T** W** M***", "DBSSSGSG", null);
        String lookup = ((ProxyResolved) hub.lookupProxy(TENANT, new ProxyQuery("MOBILE", "+6591112222", null))).lookupId();
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, paynow("E2E-PN-4", 2_500, lookup));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-PN-4", HubStatus.ACSC));
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 2500");
    }

    @Test
    void anOnUsPayeeInAnotherCurrencyIsRefusedWithAg01AndNothingIsBooked() {
        assertThat(hub.submit(TENANT, ownTransfer("E2E-CCY-1", 10_000, ROHAN_USD, null))).isEqualTo(new Rejected("AG01", null));
        assertThat(hub.submit(TENANT, paynow("E2E-CCY-2", 10_000, paynowLookup(ROHAN_USD)))).isEqualTo(new Rejected("AG01", null));
        assertThat(hub.status(TENANT, "E2E-CCY-1")).isEmpty();
        assertThat(books.calls).isEmpty();
    }

    @Test
    void aTransferToThePayersOwnAccountIsRefusedWithAc01() {
        assertThat(hub.submit(TENANT, ownTransfer("E2E-SELF-1", 10_000, SATISH, null))).isEqualTo(new Rejected("AC01", null));
        hub.registerProxy(TENANT, new ProxyRegistrationRequest("MOBILE", "+6591234567", "C-SATISH", SATISH, "Satish Kumar"));
        String own = ((ProxyResolved) hub.lookupProxy(TENANT, new ProxyQuery("MOBILE", "+6591234567", null))).lookupId();
        assertThat(hub.submit(TENANT, paynow("E2E-SELF-2", 10_000, own))).isEqualTo(new Rejected("AC01", null));
        assertThat(books.calls).isEmpty();
    }

    @Test
    void aProxyHeldAtThisBankWithNoAccountBehindItIsRefusedWithAc01() {
        hub.setProxy(TENANT, "UEN", "202400001A", "H**** S****", "HORUSSGSG", null);
        String lookup = ((ProxyResolved) hub.lookupProxy(TENANT, new ProxyQuery("UEN", "202400001A", null))).lookupId();
        assertThat(hub.submit(TENANT, paynow("E2E-NOACC-1", 1_000, lookup))).isEqualTo(new Rejected("AC01", null));
        assertThat(books.calls).isEmpty();
    }

    /**
     * #602: the credit leg cannot be booked after every attempt. The payment is not settled: it stays at ACSP, so the bank's status
     * checks mark it UNKNOWN and open a repair case, and no ACSC is ever sent for a transfer that only debited.
     */
    @Test
    void aCreditLegThatIsNeverBookedLeavesThePaymentUnsettledForRepair() {
        books.failCreditNext = 100;
        script("E2E-STUCK-1", "SETTLE", List.of("ACCP", "ACSP", "ACSC"));
        Acknowledged ack = (Acknowledged) hub.submit(TENANT, paynow("E2E-STUCK-1", 2_500, paynowLookup(ROHAN)));

        await().atMost(WAIT).until(() -> books.creditAttempts.get() >= 5);
        await().pollDelay(Duration.ofMillis(200)).atMost(WAIT).until(() -> true);
        assertThat(books.creditAttempts.get()).isEqualTo(5);
        assertThat(pushedStatus("E2E-STUCK-1", HubStatus.ACSC)).isFalse();
        var status = hub.status(TENANT, "E2E-STUCK-1").orElseThrow();
        assertThat(status.status()).isEqualTo(HubStatus.ACSP);
        assertThat(status.status().isFinal()).isFalse();
        assertThat(books.calls).containsExactly("DEBIT " + ack.hubReference() + " 2500");
        assertThat(hub.describe(TENANT)).contains("unbooked=1");
    }

    @Test
    void anOwnTransferIsSettledOnlyAfterBothLegsAreBooked() {
        books.failCreditNext = 2;
        hub.submit(TENANT, ownTransfer("E2E-ORDER-1", 10_000, SAVINGS, null));

        await().atMost(WAIT).until(() -> pushedStatus("E2E-ORDER-1", HubStatus.ACSC));
        assertThat(books.calls).hasSize(2); // the ACSC went out after the credit was booked
    }

    @Test
    void theLinkIsOffByDefault() {
        SimulatedHubProperties defaults = new SimulatedHubProperties(false, null, null, null, null, null, null, null, null, null, null, null, null, null);
        assertThat(defaults.controlEnabled()).isFalse();
        assertThat(defaults.coreLink().enabled()).isFalse();
    }

    /** The core's books for Satish's Everyday and Savings, booking each reference once per direction like the core simulator. */
    static final class Books implements SimulatedCoreLink {
        final List<String> calls = new CopyOnWriteArrayList<>();
        final Map<String, String> booked = new HashMap<>();
        volatile long balanceMinor = 500_000;
        volatile long savingsMinor = 1_000_000;
        volatile long rohanMinor = 200_000;
        volatile long cardCollectionMinor;
        final java.util.concurrent.atomic.AtomicInteger creditAttempts = new java.util.concurrent.atomic.AtomicInteger();
        volatile long earmarkedMinor;
        volatile String status = "ACTIVE";
        volatile boolean reachable = true;
        volatile int failNext;
        volatile int failCreditNext;

        @Override
        public void advanceClock(String tenantId, java.time.Duration by) {
        }

        @Override
        public FundsCheck checkFunds(String tenantId, String accountId, Money amount) {
            if (!reachable) {
                return new CoreUnreachable("down");
            }
            if (!"ACTIVE".equals(status)) {
                return new Blocked(status);
            }
            long available = balanceMinor - earmarkedMinor;
            return available < amount.minorUnits() ? new Insufficient(available) : new Sufficient();
        }

        @Override
        public AccountCheck checkAccount(String tenantId, String accountId, String currency) {
            if (!reachable) {
                return AccountCheck.UNREACHABLE;
            }
            if (ROHAN_USD.equals(accountId)) {
                return "USD".equals(currency) ? AccountCheck.KNOWN : AccountCheck.OTHER_CURRENCY;
            }
            return SATISH.equals(accountId) || SAVINGS.equals(accountId) || ROHAN.equals(accountId)
                    || CARD_COLLECTION.equals(accountId) ? AccountCheck.KNOWN : AccountCheck.UNKNOWN;
        }

        @Override
        public synchronized void debit(String tenantId, String accountId, Money amount, String reference, String holdId) {
            book(accountId, reference, "DEBIT", amount.minorUnits() + (holdId == null ? "" : " hold " + holdId), -amount.minorUnits());
        }

        @Override
        public synchronized void credit(String tenantId, String accountId, Money amount, String reference) {
            if (!SATISH.equals(accountId)) {
                creditAttempts.incrementAndGet();
            }
            if (failCreditNext > 0 && !SATISH.equals(accountId)) {
                failCreditNext--;
                throw new IllegalStateException("core-acl answered 503");
            }
            book(accountId, reference, "CREDIT", String.valueOf(amount.minorUnits()), amount.minorUnits());
        }

        private void book(String accountId, String reference, String direction, String detail, long delta) {
            if (failNext > 0) {
                failNext--;
                throw new IllegalStateException("core-acl answered 503");
            }
            String call = direction + " " + reference + " " + detail + (SATISH.equals(accountId) ? "" : " on " + accountId);
            if (booked.putIfAbsent(reference + " " + direction, call) == null) {
                calls.add(call);
                if (SAVINGS.equals(accountId)) {
                    savingsMinor += delta;
                } else if (ROHAN.equals(accountId)) {
                    rohanMinor += delta;
                } else if (CARD_COLLECTION.equals(accountId)) {
                    cardCollectionMinor += delta;
                } else {
                    balanceMinor += delta;
                }
            }
        }
    }
}
