package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** #317: the screening step must be given the biller code, or a bill reaches the screening with no name to screen. */
class ScreenStepInputsTest {

    @Test
    void theScreenPartyStepIsGivenTheCreditorKindAndTheBillerCode() throws Exception {
        String bpmn = Files.readString(Path.of("src/main/resources/processes/payment-order.bpmn"));
        Matcher m = Pattern.compile("<bpmn:serviceTask id=\"screen-party\".*?</bpmn:serviceTask>", Pattern.DOTALL).matcher(bpmn);
        assertThat(m.find()).isTrue();
        assertThat(m.group()).contains("<horus:input name=\"creditorKind\"").contains("<horus:input name=\"billerCode\" value=\"${instance.billerCode}\"/>");
    }
}
