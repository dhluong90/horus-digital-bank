package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter;
import com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter.Violation;
import com.horus.bap.paymentprocess.domain.model.StageDecision;
import com.horus.bap.paymentprocess.domain.model.SubprocessEnvelope;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BpmnSubprocessLinterTest {

    private final BpmnSubprocessLinter linter = new BpmnSubprocessLinter();

    private static final String CONFORMING_SUBPROCESS = """
            <?xml version="1.0" encoding="UTF-8"?>
            <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                              xmlns:horus="urn:horus-bpm:bpmn:extensions:v1"
                              id="Definitions_sample" targetNamespace="urn:horus-bank:payments">
              <bpmn:process id="pay-sample-v1" isExecutable="true">
                <bpmn:startEvent id="start"/>
                <bpmn:serviceTask id="step" horus:handler="sample.step" horus:resultVariable="result"/>
                <bpmn:endEvent id="end"/>
                <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="step"/>
                <bpmn:sequenceFlow id="f2" sourceRef="step" targetRef="end"/>
              </bpmn:process>
            </bpmn:definitions>
            """;

    private static final String CONFORMING_PARENT = """
            <?xml version="1.0" encoding="UTF-8"?>
            <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                              xmlns:horus="urn:horus-bpm:bpmn:extensions:v1"
                              id="Definitions_parent" targetNamespace="urn:horus-bank:payments">
              <bpmn:process id="payment-order" isExecutable="true">
                <bpmn:startEvent id="start"/>
                <bpmn:callActivity id="call-eligibility" calledElement="pay-eligibility-v1">
                  <bpmn:extensionElements>
                    <horus:input name="paymentId" value="${instance.paymentId}"/>
                    <horus:output name="eligibility" from="result"/>
                  </bpmn:extensionElements>
                </bpmn:callActivity>
                <bpmn:exclusiveGateway id="el-gw" default="el-repair"/>
                <bpmn:endEvent id="end-ok"/>
                <bpmn:endEvent id="end-repair"/>
                <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="call-eligibility"/>
                <bpmn:sequenceFlow id="f2" sourceRef="call-eligibility" targetRef="el-gw"/>
                <bpmn:sequenceFlow id="el-ok" sourceRef="el-gw" targetRef="end-ok"/>
                <bpmn:sequenceFlow id="el-repair" sourceRef="el-gw" targetRef="end-repair"/>
              </bpmn:process>
            </bpmn:definitions>
            """;

    @Test
    void conformingSubprocessAndParentPassAllLintRules() {
        assertThat(linter.lintSubprocess(CONFORMING_SUBPROCESS)).isEmpty();
        assertThat(linter.lintParent(CONFORMING_PARENT)).isEmpty();
    }

    @Test
    void theConfirmAheadSubprocessKeepsTheSubprocessRules() throws Exception {
        String xml = new org.springframework.core.io.ClassPathResource("processes/pay-approve-ahead-v1.bpmn")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(linter.lintSubprocess(xml)).isEmpty();
    }

    /** #740: the customer can change the amount while a payment waits for its day, so no later step may use the one the case started with. */
    @Test
    void everyStepAfterTheWaitTakesTheAmountFromTheOrder() throws Exception {
        String xml = new org.springframework.core.io.ClassPathResource("processes/payment-order.bpmn")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        String afterTheWait = xml.substring(xml.indexOf("<bpmn:serviceTask id=\"refresh-order\""));
        assertThat(afterTheWait).contains("${instance.order.amountMinor}").doesNotContain("${instance.amount");
    }

    @Test
    void invalidSubprocessKeyFailsWithLintKeyVersion() {
        String bad = CONFORMING_SUBPROCESS.replace("pay-sample-v1", "sample_process");
        List<Violation> violations = linter.lintSubprocess(bad);
        assertThat(violations).extracting(Violation::ruleId).contains(BpmnSubprocessLinter.LINT_KEY_VERSION);
    }

    @Test
    void uncaughtErrorEndEventFailsWithLintNoUncaughtErrorEnd() {
        String bad = CONFORMING_SUBPROCESS.replace("<bpmn:endEvent id=\"end\"/>",
                "<bpmn:endEvent id=\"end\"><bpmn:errorEventDefinition errorRef=\"ERR\"/></bpmn:endEvent>");
        List<Violation> violations = linter.lintSubprocess(bad);
        assertThat(violations).extracting(Violation::ruleId).contains(BpmnSubprocessLinter.LINT_NO_UNCAUGHT_ERROR_END);
    }

    @Test
    void pinnedCalledVersionFailsWithLintNoCalledVersion() {
        String bad = CONFORMING_PARENT.replace("calledElement=\"pay-eligibility-v1\"",
                "calledElement=\"pay-eligibility-v1\" horus:calledVersion=\"1\"");
        List<Violation> violations = linter.lintParent(bad);
        assertThat(violations).extracting(Violation::ruleId).contains(BpmnSubprocessLinter.LINT_NO_CALLED_VERSION);
    }

    @Test
    void horusInOrMissingResultOutputFailsWithLintCallSingleResultOutput() {
        String withIn = CONFORMING_PARENT.replace("<horus:input name=\"paymentId\" value=\"${instance.paymentId}\"/>",
                "<horus:in source=\"all\"/><horus:input name=\"paymentId\" value=\"${instance.paymentId}\"/>");
        assertThat(linter.lintParent(withIn)).extracting(Violation::ruleId)
                .contains(BpmnSubprocessLinter.LINT_CALL_SINGLE_RESULT_OUTPUT);

        String withoutResult = CONFORMING_PARENT.replace("<horus:output name=\"eligibility\" from=\"result\"/>", "");
        assertThat(linter.lintParent(withoutResult)).extracting(Violation::ruleId)
                .contains(BpmnSubprocessLinter.LINT_CALL_SINGLE_RESULT_OUTPUT);
    }

    @Test
    void gatewayAfterCallWithoutDefaultFlowFailsWithLintGatewayDefaultFlow() {
        String bad = CONFORMING_PARENT.replace(" default=\"el-repair\"", "");
        List<Violation> violations = linter.lintParent(bad);
        assertThat(violations).extracting(Violation::ruleId).contains(BpmnSubprocessLinter.LINT_GATEWAY_DEFAULT_FLOW);
    }

    @Test
    void tenantOverridePassesMatchingHeaderAndFailsStaleBaseVersionOrContractHash() {
        String validOverride = CONFORMING_SUBPROCESS.replace("id=\"pay-sample-v1\"",
                "id=\"pay-sample-v1\" horus:baseVersion=\"2\" horus:contractHash=\"sha256:abc\"");
        assertThat(linter.lintOverride(validOverride, 2, "sha256:abc")).isEmpty();

        String staleOverride = CONFORMING_SUBPROCESS.replace("id=\"pay-sample-v1\"",
                "id=\"pay-sample-v1\" horus:baseVersion=\"1\" horus:contractHash=\"sha256:old\"");
        List<Violation> violations = linter.lintOverride(staleOverride, 2, "sha256:abc");
        assertThat(violations).extracting(Violation::ruleId).containsExactlyInAnyOrder(
                BpmnSubprocessLinter.LINT_OVERRIDE_BASE_VERSION,
                BpmnSubprocessLinter.LINT_OVERRIDE_CONTRACT_HASH);
    }

    @Test
    void envelopeAndResultRoundTripPreservesOutcomeDecisionsAndFacts() {
        var env = new SubprocessEnvelope("pmt_1", "uetr-1", "SG_P2P", "PWA", 3, 1, false);
        assertThat(env.toVariables()).containsEntry("stageEnabled", false).containsEntry("occurrence", 1);

        SubprocessResult skipped = SubprocessResult.skipped();
        assertThat(SubprocessResult.fromMap(skipped.toMap())).isEqualTo(skipped);

        var decision = new StageDecision("pay-eligibility", 2, "ELIG-01");
        var res = SubprocessResult.ok("ELIGIBLE", List.of(decision), Map.of("segment", "STANDARD"));
        assertThat(SubprocessResult.fromMap(res.toMap())).isEqualTo(res);
    }
}
