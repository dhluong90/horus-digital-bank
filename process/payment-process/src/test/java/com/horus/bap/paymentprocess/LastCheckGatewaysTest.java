package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.List;
import java.util.stream.IntStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/** After the last check (#716) a payment goes on only when the check says so; no answer or one nobody planned for goes to an operator. */
class LastCheckGatewaysTest {

    private static final String BPMN = "http://www.omg.org/spec/BPMN/20100524/MODEL";

    private static List<Element> all(Document d, String name) {
        var nodes = d.getElementsByTagNameNS(BPMN, name);
        return IntStream.range(0, nodes.getLength()).mapToObj(i -> (Element) nodes.item(i)).toList();
    }

    @ParameterizedTest
    @CsvSource({"ask-gw, tell-waiting", "send-gw, authorise-order"})
    void onlyAClearAnswerLetsThePaymentGoOn(String gateway, String next) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        try (InputStream in = getClass().getResourceAsStream("/processes/payment-order.bpmn")) {
            Document process = factory.newDocumentBuilder().parse(in);
            String byDefault = all(process, "exclusiveGateway").stream().filter(g -> gateway.equals(g.getAttribute("id"))).findFirst().orElseThrow()
                    .getAttribute("default");
            var flows = all(process, "sequenceFlow").stream().filter(f -> gateway.equals(f.getAttribute("sourceRef"))).toList();

            assertThat(flows).filteredOn(f -> byDefault.equals(f.getAttribute("id"))).singleElement()
                    .satisfies(f -> assertThat(f.getAttribute("targetRef")).isEqualTo("repair-stub"));
            assertThat(flows).filteredOn(f -> next.equals(f.getAttribute("targetRef"))).singleElement()
                    .satisfies(f -> assertThat(f.getTextContent().strip()).isEqualTo("stops.stopped == false"));
        }
    }
}
