package com.horus.bap.paymentprocess.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.paymentprocess.application.port.in.StepUpSteps.Ask;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.AlertCommand;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.SentAlert;
import com.horus.bap.paymentprocess.application.port.out.DownstreamRejectedException;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Done;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refusal;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refused;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.NameCheck;
import com.horus.bap.paymentprocess.application.port.out.StepUpRequirements;
import com.horus.bap.paymentprocess.application.port.out.StepUpTokenVault;
import com.horus.bap.paymentprocess.config.StepUpWaitProperties;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** How long a payment waits for its customer, how the wait ends, and what the customer is told (#716, D-155). Asked at 10:00. */
class ConfirmWaitTest {

    static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");
    static final String BANK = "bank-a";
    static final String ID = "pmt_1";
    static final String LIM = "lim_01J8Z3K4M5N6P7Q8R9S0T1V2W3";

    /** What the table keeps: the first time wins, the first end wins. */
    static final class Waits implements StepUpRequirements {
        final Map<String, Instant> by = new HashMap<>();
        final Map<String, End> ends = new HashMap<>();

        @Override
        public void notNeeded(String tenantId, String paymentId) {
        }

        @Override
        public Instant open(String tenantId, String paymentId, Requirement requirement, Instant confirmBy) {
            by.putIfAbsent(paymentId, confirmBy);
            return by.get(paymentId);
        }

        @Override
        public void close(String tenantId, String paymentId, End end) {
            ends.putIfAbsent(paymentId, end);
        }

        @Override
        public Optional<Instant> confirmBy(String tenantId, String paymentId) {
            return Optional.ofNullable(by.get(paymentId));
        }

        @Override
        public List<ToConfirm> findToConfirm(String tenantId, String customerId, Instant now, Instant since, int limit) {
            throw new AssertionError("not read here");
        }

        @Override
        public Optional<Requirement> find(String tenantId, String paymentId) {
            throw new AssertionError("not read here");
        }
    }

    final Waits waits = new Waits();
    final StepUpWaitProperties settings = bind(Map.of("payment-process.step-up.after-release.tenants.bank-b", "PT30M"));
    String pinned;
    private Boolean renewable;

    private static StepUpWaitProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values)).bindOrCreate("payment-process.step-up", StepUpWaitProperties.class);
    }

    @SuppressWarnings("unchecked")
    private static <T> T port(Class<T> type, BiFunction<String, Object[], Object> answer) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, m, args) -> answer.apply(m.getName(), args));
    }

    private static Order order(String status, Instant rateEnd) {
        return new Order(ID, status, false, null, null, null, null, null, null, rateEnd);
    }

    private StepUpStepsService steps(Instant now, Instant rateEnd, Instant lookupEnd, String statusAfterRefusal) {
        OrdersV2Gateway orders = port(OrdersV2Gateway.class, (method, a) -> switch (method) {
            case "requestAuthorisation" -> {
                pinned = (String) a[3];
                yield new Done(order("PENDING_AUTH", rateEnd));
            }
            case "expire" -> statusAfterRefusal == null ? new Done(order("EXPIRED", null))
                    : new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "moved"));
            case "get" -> order(statusAfterRefusal, null);
            case "sign" -> new Done(order("VALIDATED", null));
            default -> throw new AssertionError("unexpected call " + method);
        });
        PaymentsGateway payments = port(PaymentsGateway.class, (method, a) ->
                Optional.of(new NameCheck(lookupEnd, renewable)));
        StepUpTokenVault vault = port(StepUpTokenVault.class, (method, a) -> Optional.of("sut_1"));
        return new StepUpStepsService(orders, settings::windowFor, Clock.fixed(now, ZoneOffset.UTC), 3, vault, waits, new NameCheckValidity(payments),
                settings.sendMargin());
    }

    private Map<String, Object> ask(String tenant, boolean released, Instant rateEnd, Instant lookupEnd) {
        return steps(NOW, rateEnd, lookupEnd, null).requestAuthorisation(tenant, "k", ID,
                new Ask("STEP_UP", null, LIM, lookupEnd == null ? null : "pxl_1", released));
    }

    @Test
    void aReleasedPaymentWaitsTwoHoursOrTheBanksOwnTimeAndAnyOtherFiveMinutes() {
        assertThat(ask(BANK, true, null, null)).containsEntry("confirmBy", "2026-12-28T12:00:00Z").containsEntry("lapseCode", "");
        assertThat(pinned).isEqualTo(LIM);
        waits.by.clear();
        assertThat(ask("bank-b", true, null, null)).containsEntry("confirmBy", "2026-12-28T10:30:00Z");
        waits.by.clear();
        assertThat(ask(BANK, false, null, null)).containsEntry("confirmBy", "2026-12-28T10:05:00Z");
    }

    @Test
    void theWaitEndsBeforeTheRateOrTheNameCheckDoesAndSaysWhich() {
        assertThat(ask(BANK, true, NOW.plusSeconds(60), null)).containsEntry("confirmBy", "2026-12-28T10:00:55Z")
                .containsEntry("lapseCode", "FX_QUOTE_EXPIRED");
        waits.by.clear();
        assertThat(ask(BANK, true, null, NOW.plusSeconds(300))).containsEntry("confirmBy", "2026-12-28T10:04:55Z")
                .containsEntry("lapseCode", "PROXY_LOOKUP_EXPIRED");
    }

    @Test
    void aCheckThatIsRenewedLeavesTheWholeTimeAndOneThatCannotBeLeavesNone() {
        renewable = true;
        assertThat(ask(BANK, true, null, NOW.minusSeconds(3600))).containsEntry("confirmBy", "2026-12-28T12:00:00Z").containsEntry("lapseCode", "");
        waits.by.clear();
        renewable = false;
        Map<String, Object> none = ask(BANK, true, null, NOW.plusSeconds(300));
        assertThat(Instant.parse((String) none.get("confirmBy"))).isBefore(NOW);
        assertThat(none).containsEntry("lapseCode", "PROXY_LOOKUP_EXPIRED");
    }

    @Test
    void askingAgainNeverMovesTheTime() {
        ask(BANK, true, null, null);
        var again = steps(NOW.plusSeconds(90), null, null, null).requestAuthorisation(BANK, "k", ID, new Ask("STEP_UP", null, LIM, null, true));
        assertThat(again).containsEntry("confirmBy", "2026-12-28T12:00:00Z");
    }

    @Test
    void theTimeItselfIsTooLate() {
        var steps = steps(NOW, null, null, null);
        assertThat(steps.passed(NOW.plusMillis(1))).isFalse();
        assertThat(steps.passed(NOW)).isTrue();
    }

    @Test
    void anEndByTimeIsKeptAsNotConfirmedWithTheReasonThatEndedIt() {
        assertThat(steps(NOW, null, null, null).expire(BANK, "k", ID, false, null)).containsEntry("reasonCode", "STEP_UP_EXPIRED")
                .containsEntry("notConfirmed", true);
        assertThat(waits.ends).containsEntry(ID, StepUpRequirements.End.NOT_CONFIRMED);
        assertThat(steps(NOW, null, null, null).expire(BANK, "k", ID, false, "FX_QUOTE_EXPIRED")).containsEntry("reasonCode", "FX_QUOTE_EXPIRED")
                .containsEntry("reasonMessage", "The rate has run out. Nothing was sent. Get a new rate and confirm again.");
        assertThat(steps(NOW, null, null, null).expire(BANK, "k", ID, false, "PROXY_LOOKUP_EXPIRED"))
                .containsEntry("reasonMessage", "The name check timed out. Nothing was sent. Check the name again.");
    }

    @Test
    void tooManyWrongCodesIsNotToldAsNotConfirmedInTime() {
        assertThat(steps(NOW, null, null, null).expire(BANK, "k", ID, true, null)).containsEntry("reasonCode", "STEP_UP_ATTEMPTS_EXCEEDED")
                .containsEntry("notConfirmed", false);
        assertThat(waits.ends).containsEntry(ID, StepUpRequirements.End.ENDED);
    }

    @Test
    void aConfirmationThatCameFirstWinsOverTheEndOfTheWait() {
        assertThat(steps(NOW, null, null, "VALIDATED").expire(BANK, "k", ID, false, null)).containsEntry("outcome", "SIGNED")
                .containsEntry("notConfirmed", false);
        assertThat(waits.ends).containsEntry(ID, StepUpRequirements.End.CONFIRMED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT4M59S", "PT24H0.001S"})
    void theBankCannotSetAWaitAfterAReleaseOutsideFiveMinutesToADay(String timeout) {
        assertThatThrownBy(() -> bind(Map.of("payment-process.step-up.after-release.timeout", timeout)))
                .hasStackTraceContaining("after-release.timeout must be between PT5M and PT24H");
        assertThatThrownBy(() -> bind(Map.of("payment-process.step-up.after-release.tenants.bank-a", timeout)))
                .hasStackTraceContaining("after-release.tenants.bank-a must be between");
    }

    @Test
    void theListCannotForgetAPaymentBeforeTheLongestWaitOfAnyBankIsOver() {
        Map<String, String> values = Map.of("payment-process.step-up.after-release.tenants.bank-a", "PT24H",
                "payment-process.step-up.not-confirmed-listed-for", "PT24H", "payment-process.step-up.requirement-retention", "PT47H");
        assertThatThrownBy(() -> bind(values)).hasStackTraceContaining("must outlast the longest wait of any tenant (PT24H)");
        Map<String, String> enough = new HashMap<>(values);
        enough.put("payment-process.step-up.requirement-retention", "PT48H");
        assertThat(bind(enough).requirementRetention()).isEqualTo(Duration.ofHours(48));
    }

    // ---- the messages ------------------------------------------------------------------------------------------------

    private static final Map<ConfirmMessages.Kind, ConfirmMessages.Message> TEXTS = Map.of(
            ConfirmMessages.Kind.WAITING, new ConfirmMessages.Message("PUSH", "payment-waiting", "Your payment is waiting."),
            ConfirmMessages.Kind.NOT_CONFIRMED, new ConfirmMessages.Message("PUSH", "payment-not-confirmed", "Nothing was sent."));

    @Test
    void aMessageIsTriedAgainWithTheSameKeyAndCarriesNothingAboutThePayment() {
        List<String> keys = new ArrayList<>();
        CustomerGateway customers = port(CustomerGateway.class, (method, a) -> {
            keys.add((String) a[1]);
            if (keys.size() < 3) {
                throw new DownstreamUnavailableException("customer is down", null);
            }
            assertThat(a[2]).isEqualTo(new AlertCommand("C-1001", "PUSH", "PAYMENT_WAITING", "payment-waiting", "Your payment is waiting.",
                    null, null, null));
            return new SentAlert("alt_1", "SENT");
        });
        new ConfirmMessages(customers, TEXTS, List.of(Duration.ZERO, Duration.ZERO), d -> { })
                .tell(BANK, "C-1001", ID, ConfirmMessages.Kind.WAITING);
        assertThat(keys).hasSize(3).containsOnly("pmt_1:confirm-message:WAITING");
    }

    @Test
    void aMessageThatCannotBeSentNeverStopsThePayment() {
        List<String> tries = new ArrayList<>();
        CustomerGateway down = port(CustomerGateway.class, (method, a) -> {
            tries.add("down");
            throw new DownstreamUnavailableException("customer is down", null);
        });
        new ConfirmMessages(down, TEXTS, List.of(Duration.ZERO), d -> { }).tell(BANK, "C-1001", ID, ConfirmMessages.Kind.NOT_CONFIRMED);
        assertThat(tries).hasSize(2);
        CustomerGateway refuses = port(CustomerGateway.class, (method, a) -> {
            tries.add("refused");
            throw new DownstreamRejectedException("customer refused", null);
        });
        new ConfirmMessages(refuses, TEXTS, List.of(Duration.ZERO), d -> { }).tell(BANK, "C-1001", ID, ConfirmMessages.Kind.NOT_CONFIRMED);
        assertThat(tries).hasSize(3);
    }
}
