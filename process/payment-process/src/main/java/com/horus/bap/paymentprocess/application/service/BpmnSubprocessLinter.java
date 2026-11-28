package com.horus.bap.paymentprocess.application.service;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * Validates payment BPMN subprocesses, parent definitions, and tenant overrides against ADR-0007 and design section 7.
 */
public class BpmnSubprocessLinter {

    public static final String LINT_KEY_VERSION = "LINT_KEY_VERSION";
    public static final String LINT_NO_UNCAUGHT_ERROR_END = "LINT_NO_UNCAUGHT_ERROR_END";
    public static final String LINT_NO_CALLED_VERSION = "LINT_NO_CALLED_VERSION";
    public static final String LINT_CALL_SINGLE_RESULT_OUTPUT = "LINT_CALL_SINGLE_RESULT_OUTPUT";
    public static final String LINT_GATEWAY_DEFAULT_FLOW = "LINT_GATEWAY_DEFAULT_FLOW";
    public static final String LINT_OVERRIDE_BASE_VERSION = "LINT_OVERRIDE_BASE_VERSION";
    public static final String LINT_OVERRIDE_CONTRACT_HASH = "LINT_OVERRIDE_CONTRACT_HASH";

    private static final String BPMN_NS = "http://www.omg.org/spec/BPMN/20100524/MODEL";
    private static final String HORUS_NS = "urn:horus-bpm:bpmn:extensions:v1";
    private static final Pattern SUBPROCESS_KEY_PATTERN = Pattern.compile("^pay-[a-z0-9-]+-v[0-9]+$");

    public record Violation(String ruleId, String elementId, String message) {
    }

    public List<Violation> lintSubprocess(String xml) {
        Document doc = parse(xml);
        List<Violation> violations = new ArrayList<>();
        for (Element proc : elements(doc, "process")) {
            String id = proc.getAttribute("id");
            if (!SUBPROCESS_KEY_PATTERN.matcher(id).matches()) {
                violations.add(new Violation(LINT_KEY_VERSION, id,
                        "Subprocess id must match pay-<name>-v<major> (ADR-0007 D1)"));
            }
            for (Element end : childElements(proc, "endEvent")) {
                if (!childElements(end, "errorEventDefinition").isEmpty()) {
                    violations.add(new Violation(LINT_NO_UNCAUGHT_ERROR_END, end.getAttribute("id"),
                            "Subprocess endEvent must not throw an uncaught BPMN error (ADR-0007 D2.3, EG-1)"));
                }
            }
            lintCallActivitiesAndGateways(proc, violations);
        }
        return List.copyOf(violations);
    }

    public List<Violation> lintParent(String xml) {
        Document doc = parse(xml);
        List<Violation> violations = new ArrayList<>();
        for (Element proc : elements(doc, "process")) {
            lintCallActivitiesAndGateways(proc, violations);
        }
        return List.copyOf(violations);
    }

    public List<Violation> lintOverride(String overrideXml, int expectedBaseVersion, String expectedContractHash) {
        List<Violation> violations = new ArrayList<>(lintSubprocess(overrideXml));
        Document doc = parse(overrideXml);
        for (Element proc : elements(doc, "process")) {
            String id = proc.getAttribute("id");
            String baseVersion = horusAttr(proc, "baseVersion");
            if (baseVersion == null || baseVersion.isBlank()) {
                violations.add(new Violation(LINT_OVERRIDE_BASE_VERSION, id,
                        "Override process must declare horus:baseVersion"));
            } else {
                int actual;
                try {
                    actual = Integer.parseInt(baseVersion.trim());
                } catch (NumberFormatException e) {
                    actual = -1;
                }
                if (actual != expectedBaseVersion) {
                    violations.add(new Violation(LINT_OVERRIDE_BASE_VERSION, id,
                            "Override baseVersion " + baseVersion + " does not match expected baseVersion " + expectedBaseVersion));
                }
            }

            String contractHash = horusAttr(proc, "contractHash");
            if (contractHash == null || contractHash.isBlank() || !contractHash.equals(expectedContractHash)) {
                violations.add(new Violation(LINT_OVERRIDE_CONTRACT_HASH, id,
                        "Override contractHash does not match base subprocess contractHash " + expectedContractHash));
            }
        }
        return List.copyOf(violations);
    }

    private static void lintCallActivitiesAndGateways(Element proc, List<Violation> violations) {
        Set<String> callIds = new HashSet<>();
        for (Element call : childElements(proc, "callActivity")) {
            String callId = call.getAttribute("id");
            callIds.add(callId);

            String calledVersion = horusAttr(call, "calledVersion");
            if (calledVersion != null && !calledVersion.isBlank()) {
                violations.add(new Violation(LINT_NO_CALLED_VERSION, callId,
                        "Call activity must not pin horus:calledVersion (ADR-0007 D5, EG-3)"));
            }

            String calledElement = call.getAttribute("calledElement");
            if (calledElement.startsWith("pay-")) {
                if (!horusElements(call, "in").isEmpty()) {
                    violations.add(new Violation(LINT_CALL_SINGLE_RESULT_OUTPUT, callId,
                            "Call activity must not use horus:in; declare named inputs only (ADR-0007)"));
                }
                boolean hasResultOutput = horusElements(call, "output").stream()
                        .anyMatch(out -> "result".equals(out.getAttribute("from")));
                if (!hasResultOutput) {
                    violations.add(new Violation(LINT_CALL_SINGLE_RESULT_OUTPUT, callId,
                            "Call activity to " + calledElement + " must map single output from=\"result\""));
                }
            }
        }

        Map<String, Set<String>> incomingSources = new HashMap<>();
        Map<String, Set<String>> outgoingIds = new HashMap<>();
        for (Element flow : childElements(proc, "sequenceFlow")) {
            String flowId = flow.getAttribute("id");
            String src = flow.getAttribute("sourceRef");
            String dst = flow.getAttribute("targetRef");
            incomingSources.computeIfAbsent(dst, k -> new HashSet<>()).add(src);
            outgoingIds.computeIfAbsent(src, k -> new HashSet<>()).add(flowId);
        }

        for (Element gw : childElements(proc, "exclusiveGateway")) {
            String gwId = gw.getAttribute("id");
            Set<String> sources = incomingSources.getOrDefault(gwId, Set.of());
            boolean followsCall = sources.stream().anyMatch(callIds::contains);
            if (followsCall) {
                String def = gw.getAttribute("default");
                Set<String> out = outgoingIds.getOrDefault(gwId, Set.of());
                if (def.isBlank() || (!out.isEmpty() && !out.contains(def))) {
                    violations.add(new Violation(LINT_GATEWAY_DEFAULT_FLOW, gwId,
                            "Exclusive gateway after call activity must specify a valid default flow to repair (ADR-0007 D2.2)"));
                }
            }
        }
    }

    private static Document parse(String xml) {
        if (xml == null || xml.isBlank()) {
            throw new IllegalArgumentException("BPMN XML must not be blank");
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid BPMN XML: " + e.getMessage(), e);
        }
    }

    private static List<Element> elements(Document doc, String localName) {
        NodeList nl = doc.getElementsByTagNameNS(BPMN_NS, localName);
        if (nl.getLength() == 0) {
            nl = doc.getElementsByTagName("bpmn:" + localName);
        }
        return toElementList(nl);
    }

    private static List<Element> childElements(Element parent, String localName) {
        List<Element> result = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && matchesLocalName(el, localName)) {
                result.add(el);
            }
        }
        return result;
    }

    private static List<Element> horusElements(Element parent, String localName) {
        List<Element> result = new ArrayList<>();
        for (Element ext : childElements(parent, "extensionElements")) {
            NodeList children = ext.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node n = children.item(i);
                if (n instanceof Element el && matchesHorusLocalName(el, localName)) {
                    result.add(el);
                }
            }
        }
        return result;
    }

    private static String horusAttr(Element el, String localName) {
        String nsVal = el.getAttributeNS(HORUS_NS, localName);
        if (!nsVal.isEmpty()) {
            return nsVal;
        }
        String prefixedVal = el.getAttribute("horus:" + localName);
        return prefixedVal.isEmpty() ? null : prefixedVal;
    }

    private static boolean matchesLocalName(Element el, String localName) {
        String ln = el.getLocalName();
        return localName.equals(ln) || ("bpmn:" + localName).equals(el.getNodeName());
    }

    private static boolean matchesHorusLocalName(Element el, String localName) {
        String ln = el.getLocalName();
        return localName.equals(ln) || ("horus:" + localName).equals(el.getNodeName());
    }

    private static List<Element> toElementList(NodeList nl) {
        List<Element> list = new ArrayList<>(nl.getLength());
        for (int i = 0; i < nl.getLength(); i++) {
            if (nl.item(i) instanceof Element el) {
                list.add(el);
            }
        }
        return list;
    }
}
