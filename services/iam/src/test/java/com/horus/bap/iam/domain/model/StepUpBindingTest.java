package com.horus.bap.iam.domain.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StepUpBindingTest {

    private static final String CHALLENGE = "sup_01JZ9K3Q7M8T3V5R4N6P2B1CFA";

    @Test
    void sameFactsInAnyOrderGiveTheSameText() {
        Map<String, String> a = new LinkedHashMap<>();
        a.put("paymentId", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA");
        a.put("amountMinor", "10000");
        Map<String, String> b = new LinkedHashMap<>();
        b.put("amountMinor", "10000");
        b.put("paymentId", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA");
        assertEquals(new StepUpBinding("PAYMENT_ORDER_SIGN", a).canonical(CHALLENGE), new StepUpBinding("PAYMENT_ORDER_SIGN", b).canonical(CHALLENGE));
    }

    @Test
    void anotherAmountActionOrChallengeGivesAnotherText() {
        String sgd100 = new StepUpBinding("PAYMENT_ORDER_SIGN", Map.of("amountMinor", "10000")).canonical(CHALLENGE);
        assertNotEquals(sgd100, new StepUpBinding("PAYMENT_ORDER_SIGN", Map.of("amountMinor", "100000")).canonical(CHALLENGE));
        assertNotEquals(sgd100, new StepUpBinding("PAYEE_ADD", Map.of("amountMinor", "10000")).canonical(CHALLENGE));
        assertNotEquals(sgd100, new StepUpBinding("PAYMENT_ORDER_SIGN", Map.of("amountMinor", "10000")).canonical("sup_01JZ9K3Q7M8T3V5R4N6P2B1CFB"));
    }

    @Test
    void valuesCannotBeShiftedBetweenKeys() {
        String one = new StepUpBinding("PAYEE_ADD", Map.of("a", "1\nb=1:2", "c", "3")).canonical(CHALLENGE);
        String two = new StepUpBinding("PAYEE_ADD", Map.of("a", "1", "b", "2", "c", "3")).canonical(CHALLENGE);
        assertNotEquals(one, two);
    }

    @Test
    void refusesEmptyOrMalformedBindings() {
        assertThrows(IllegalArgumentException.class, () -> new StepUpBinding("PAYEE_ADD", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new StepUpBinding("payee add", Map.of("a", "1")));
        assertThrows(IllegalArgumentException.class, () -> new StepUpBinding("PAYEE_ADD", Map.of("bad key", "1")));
        assertThrows(IllegalArgumentException.class, () -> new StepUpBinding("PAYEE_ADD", Map.of("a", "")));
    }
}
