package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.dhluong90.bpm.rules.api.DecisionResult;
import io.github.dhluong90.bpm.rules.test.RuleSetTest;
import io.github.dhluong90.bpm.rules.test.RuleSetUnderTest;
import java.util.Map;
import org.junit.jupiter.api.Test;

@RuleSetTest("rules/pay-payee-confirmation.yaml")
class PayPayeeConfirmationRuleSetTest {

    @Test
    void ownAccountNeedsNoConfirmation(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of("method", "OWN_ACCOUNT", "nameConfirmed", false));
        assertThat(r.matchedRuleIds()).containsExactly("PC-OWN-ACCOUNT");
        assertThat(r.output("outcome", String.class)).isEqualTo("VALID");
        assertThat(r.output("confirmationMode", String.class)).isEqualTo("NONE");
    }

    @Test
    void fastAccountRequiresWarningAcknowledgement(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of("method", "FAST_ACCOUNT", "nameConfirmed", true));
        assertThat(r.matchedRuleIds()).containsExactly("PC-FAST-WARNING");
        assertThat(r.output("outcome", String.class)).isEqualTo("VALID");
        assertThat(r.output("confirmationMode", String.class)).isEqualTo("NO_NAME_CHECK_WARNING");
    }

    @Test
    void unconfirmedThirdPartyPayeeIsRejected(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of("method", "PAYNOW_MOBILE", "nameConfirmed", false));
        assertThat(r.matchedRuleIds()).containsExactly("PC-UNCONFIRMED");
        assertThat(r.output("outcome", String.class)).isEqualTo("REJECTED");
        assertThat(r.output("reasonCode", String.class)).isEqualTo("PAYEE_NOT_CONFIRMED");
    }

    @Test
    void confirmedThirdPartyPayeePasses(RuleSetUnderTest rules) {
        DecisionResult r = rules.evaluate(Map.of("method", "PAYNOW_MOBILE", "nameConfirmed", true));
        assertThat(r.matchedRuleIds()).containsExactly("PC-CONFIRMED-DEFAULT");
        assertThat(r.output("outcome", String.class)).isEqualTo("VALID");
        assertThat(r.output("confirmationMode", String.class)).isEqualTo("MASKED_NAME_CONFIRMED");
    }
}
