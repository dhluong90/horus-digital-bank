package com.horus.bap.payments.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlassian.oai.validator.OpenApiInteractionValidator;
import com.atlassian.oai.validator.model.Request;
import com.atlassian.oai.validator.model.SimpleRequest;
import com.atlassian.oai.validator.model.SimpleResponse;
import com.atlassian.oai.validator.report.ValidationReport;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

/**
 * Contract checks for the proxy and QR gaps closed by issue #290 (review of #280). The runtime resolve mode arrives with the
 * PayNow proxy and SGQR slices; until then this test pins the request shapes and the error codes generated clients see.
 */
class ProxyLookupContractTest {

    private static final Path SPEC = Path.of("api/openapi.yaml");
    private static final String LOOKUPS = "/api/v1/proxy-lookups";

    // An illustrative merchant SGQR: PayNow UEN 201403121W, fixed amount SGD 12.50, reference INV-2026-0042 (the contract only sees a string).
    private static final String SGQR =
            "00020101021226380009SG.PAYNOW010120213201403121W03010520400005303702540512.505802SG"
                    + "5913KOPI CORNER6009SINGAPORE62170113INV-2026-00426304A1B2";

    private static OpenApiInteractionValidator validator;
    private static Map<String, Object> spec;

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void load() throws IOException {
        validator = OpenApiInteractionValidator.createForSpecificationUrl(SPEC.toString()).build();
        try (InputStream in = Files.newInputStream(SPEC)) {
            spec = new Yaml().load(in);
        }
    }

    private static ValidationReport post(String body) {
        return validator.validateRequest(SimpleRequest.Builder.post(LOOKUPS)
                .withHeader("Authorization", "Bearer test")
                .withHeader("Idempotency-Key", "pxl-290")
                .withContentType("application/json")
                .withBody(body)
                .build());
    }

    @Test
    void resolveModeByProxyValueMatchesTheContract() {
        ValidationReport report = post("""
                {"partyId":"C-1001","method":"PAYNOW_MOBILE","value":"+6591112222"}""");
        assertThat(report.getMessages()).isEmpty();
    }

    @Test
    void resolveModeByQrPayloadMatchesTheContract() {
        ValidationReport report = post("""
                {"partyId":"C-1001","method":"SGQR","qrPayload":"%s"}""".formatted(SGQR));
        assertThat(report.getMessages()).isEmpty();
    }

    @Test
    void legacyRecordModeStillMatchesTheContract() {
        ValidationReport report = post("""
                {"partyId":"C-1001","proxyType":"MOBILE","proxyValue":"+6591112222",
                 "bankCode":"DBSSSGSG","accountNumber":"7171-998877-01","payeeNameMasked":"TAN W** M***","onUs":false,"ttlSeconds":300}""");
        assertThat(report.getMessages()).isEmpty();
    }

    @ParameterizedTest(name = "refused: {0}")
    @ValueSource(strings = {
        // both a proxy value and a QR payload
        "{\"method\":\"SGQR\",\"value\":\"+6591112222\",\"qrPayload\":\"000201\"}",
        // a method with neither
        "{\"method\":\"PAYNOW_MOBILE\"}",
        // resolve mode may not carry already resolved fields: the server resolves, the caller never asserts the payee
        "{\"method\":\"PAYNOW_MOBILE\",\"value\":\"+6591112222\",\"bankCode\":\"DBSSSGSG\",\"accountNumber\":\"7171-998877-01\"}",
        "{\"method\":\"SGQR\",\"qrPayload\":\"000201\",\"payeeNameMasked\":\"KOPI C*****\"}",
        "{\"method\":\"PAYNOW_MOBILE\",\"value\":\"+6591112222\",\"proxyType\":\"MOBILE\"}",
        // resolve mode never takes lifecycle fields: payments sets lookupId and expiresAt (stale name check, id collision)
        "{\"partyId\":\"C-1001\",\"method\":\"PAYNOW_MOBILE\",\"value\":\"+6591112222\",\"lookupId\":\"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB\"}",
        "{\"partyId\":\"C-1001\",\"method\":\"PAYNOW_MOBILE\",\"value\":\"+6591112222\",\"expiresAt\":\"2099-01-01T00:00:00Z\"}",
        "{\"partyId\":\"C-1001\",\"method\":\"SGQR\",\"qrPayload\":\"000201\",\"expiresAt\":\"2099-01-01T00:00:00Z\"}",
        "{\"partyId\":\"C-1001\",\"method\":\"SGQR\",\"qrPayload\":\"000201\",\"ttlSeconds\":86400}",
        "{\"partyId\":\"C-1001\",\"method\":\"SGQR\",\"qrPayload\":\"000201\",\"lookupId\":\"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB\"}",
        // resolve mode needs the party the lookup is bound to and rate-limited on
        "{\"method\":\"PAYNOW_MOBILE\",\"value\":\"+6591112222\"}",
        // record mode mixed with resolve mode
        "{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6591112222\",\"method\":\"PAYNOW_MOBILE\"}",
        // empty body
        "{}"
    })
    void aBodyThatIsNotExactlyOneShapeIsRefused(String body) {
        assertThat(post(body).hasErrors()).as("body %s", body).isTrue();
    }

    @Test
    void aResolveModeResponseNeverCarriesTheCreditorsAccount() {
        String leaking = """
                {"lookupId":"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB","partyId":"C-1001","method":"PAYNOW_MOBILE","proxyType":"MOBILE",
                 "proxyValue":"+65****2222","payeeNameMasked":"TAN W** M***","onUs":false,"status":"PENDING",
                 "bankCode":"DBSSSGSG","accountNumber":"7171-998877-01",
                 "expiresAt":"2026-12-09T10:15:00Z","createdAt":"2026-12-09T10:00:00Z"}""";
        String opaque = """
                {"lookupId":"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB","partyId":"C-1001","method":"PAYNOW_MOBILE","proxyType":"MOBILE",
                 "proxyValue":"+65****2222","payeeNameMasked":"TAN W** M***","onUs":false,"status":"PENDING",
                 "expiresAt":"2026-12-09T10:15:00Z","createdAt":"2026-12-09T10:00:00Z"}""";
        String record = """
                {"lookupId":"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB","partyId":"C-1001","proxyType":"MOBILE","proxyValue":"+6591112222",
                 "bankCode":"DBSSSGSG","accountNumber":"7171-998877-01","payeeNameMasked":"TAN W** M***","onUs":false,
                 "status":"PENDING","expiresAt":"2026-12-09T10:15:00Z","createdAt":"2026-12-09T10:00:00Z"}""";
        assertThat(created(leaking).hasErrors()).as("resolve-mode response with bankCode and accountNumber").isTrue();
        assertThat(created(opaque).getMessages()).isEmpty();
        assertThat(created(record).getMessages()).as("record mode echoes what its caller stored").isEmpty();
    }

    @Test
    void lookupsAreRateLimitedAndRecordModeHasItsOwnScope() {
        assertThat(errorCodes("/api/v1/proxy-lookups", "post")).contains("PROXY_LOOKUP_RATE_LIMITED");
        assertThat(operation("/api/v1/proxy-lookups", "post")).extractingByKey("responses").asString().contains("429");
        assertThat(description("/api/v1/proxy-lookups", "post"))
                .contains("payments:proxy-record", "never echo `value`, `qrPayload`", "never lists the proxy types");
    }

    @Test
    void theQrDecoderRulesAreStatedInTheContract() throws IOException {
        assertThat(Files.readString(SPEC)).contains("checks the CRC (tag 63", "at most two levels of nested TLV",
                "never fetches a URL");
    }

    private static ValidationReport created(String body) {
        return validator.validateResponse(LOOKUPS, Request.Method.POST,
                SimpleResponse.Builder.status(201).withContentType("application/json").withBody(body).build());
    }

    @Test
    void aQrProxyTypeOutsideResolveWithHasItsOwnDocumentedCode() {
        assertThat(errorCodes("/api/v1/proxy-lookups", "post"))
                .contains("QR_PROXY_TYPE_UNSUPPORTED", "QR_PAYLOAD_INVALID", "PAYMENT_METHOD_UNKNOWN");
        assertThat(errorCodes("/api/v2/payment-orders", "post")).contains("QR_PROXY_TYPE_UNSUPPORTED");
        assertThat(description("/api/v1/proxy-lookups", "post")).contains("422 QR_PROXY_TYPE_UNSUPPORTED");
    }

    @Test
    void everyProxyAndQrCodeNamedInTheContractIsListedOnTheOrderOperation() throws IOException {
        Matcher m = Pattern.compile("\\b(QR_[A-Z_]+|PROXY_LOOKUP_MISMATCH|NAME_CHECK_REQUIRED)\\b").matcher(Files.readString(SPEC));
        Set<String> named = new TreeSet<>();
        while (m.find()) {
            named.add(m.group(1));
        }
        assertThat(named).contains("QR_AMOUNT_MISMATCH", "QR_REFERENCE_MISMATCH", "QR_PAYLOAD_INVALID",
                "QR_PROXY_TYPE_UNSUPPORTED", "QR_EXPIRED", "PROXY_LOOKUP_MISMATCH", "NAME_CHECK_REQUIRED");
        assertThat(errorCodes("/api/v2/payment-orders", "post")).containsAll(named);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> operation(String path, String verb) {
        Map<String, Object> paths = (Map<String, Object>) spec.get("paths");
        return (Map<String, Object>) ((Map<String, Object>) paths.get(path)).get(verb);
    }

    @SuppressWarnings("unchecked")
    private static List<String> errorCodes(String path, String verb) {
        return (List<String>) operation(path, verb).get("x-horus-error-codes");
    }

    private static String description(String path, String verb) {
        return String.valueOf(operation(path, verb).get("description"));
    }
}
