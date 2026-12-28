package com.horus.bap.iam.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Signs each demo operator in at a real Keycloak with the demo realm and reads the token (#665). The API needs the role
 * {@code payments-operator} and a scope. Keycloak works both out from the realm, so a test of the file alone can pass while every
 * operator is locked out.
 */
@Testcontainers
class OperatorTokenTest {

    private static final Path DEPLOY = Path.of("../../deploy");
    private static final String REDIRECT = "http://localhost:8080/operator/cb";
    private static final String VERIFIER = "a-fixed-verifier-for-this-test-only-0123456789-abcdef";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @Container
    static final GenericContainer<?> KEYCLOAK = new GenericContainer<>(DockerImageName.parse(image()))
            .withCommand("start-dev", "--import-realm")
            .withCopyFileToContainer(MountableFile.forHostPath(DEPLOY.resolve("keycloak/horus-bank-realm.json")),
                    "/opt/keycloak/data/import/horus-bank-realm.json")
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/realms/horus-bank").forPort(8080).withStartupTimeout(Duration.ofMinutes(3)));

    private static Map<String, List<String>> catalogue;
    private static JsonNode realm;

    @BeforeAll
    static void read() throws Exception {
        catalogue = OperatorRolesRealmTest.catalogue();
        realm = JSON.readTree(Files.readString(DEPLOY.resolve("keycloak/horus-bank-realm.json")));
    }

    @ParameterizedTest
    @CsvSource({"op-maker,payments-ops-maker", "aisha,payments-ops-maker", "op-checker,payments-ops-checker",
        "daniel,payments-ops-checker", "mei,payments-ops-viewer"})
    void theTokenCarriesTheOperatorRoleAndExactlyTheScopesOfTheCatalogue(String person, String role) throws Exception {
        JsonNode token = signIn(person);

        TreeSet<String> roles = new TreeSet<>();
        token.path("realm_access").path("roles").forEach(r -> roles.add(r.asString()));
        assertThat(roles).as("roles of " + person).containsExactlyInAnyOrder("payments-operator", role);

        TreeSet<String> scopes = new TreeSet<>(List.of(token.path("scope").asString().split(" ")));
        scopes.removeIf(s -> !s.contains("payments"));
        assertThat(scopes).as("scopes of " + person).containsExactlyInAnyOrderElementsOf(catalogue.get(role));
        assertThat(token.path("azp").asString()).isEqualTo("payments-operator");

        // The decision routes refuse a maker or checker whose token does not say which customer ids the person holds (#676).
        TreeSet<String> linked = new TreeSet<>();
        token.path("linked_customer_id").forEach(v -> linked.add(v.asString()));
        if (role.equals("payments-ops-viewer")) {
            assertThat(token.has("linked_customer_id")).as("linked ids of " + person).isFalse();
        } else {
            assertThat(linked).as("linked ids of " + person).isNotEmpty().isEqualTo(attribute(person, "linked_customer_id"));
        }
    }

    /** The values of a user attribute in the realm file. */
    private static TreeSet<String> attribute(String person, String name) {
        TreeSet<String> out = new TreeSet<>();
        for (JsonNode u : realm.path("users")) {
            if (u.path("username").asString().equals(person)) {
                u.path("attributes").path(name).forEach(v -> out.add(v.asString()));
            }
        }
        return out;
    }

    /** Authorisation code with PKCE, as the back office does it. */
    private static JsonNode signIn(String person) throws Exception {
        String base = "http://" + KEYCLOAK.getHost() + ":" + KEYCLOAK.getMappedPort(8080) + "/realms/horus-bank/protocol/openid-connect";
        String challenge = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
        HttpResponse<String> page = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/auth?" + form(Map.of("client_id", "payments-operator",
                "response_type", "code", "scope", "openid", "redirect_uri", REDIRECT, "code_challenge", challenge,
                "code_challenge_method", "S256")))).build(), HttpResponse.BodyHandlers.ofString());
        String action = find("action=\"([^\"]+)\"", page.body()).replace("&amp;", "&");
        // Keycloak marks its cookies Secure, which a cookie manager would not send over plain http.
        String cookies = String.join("; ", page.headers().allValues("set-cookie").stream().map(c -> c.split(";", 2)[0]).toList());
        HttpResponse<String> login = HTTP.send(post(action, Map.of("username", person, "password", password(person)))
                .header("Cookie", cookies).build(), HttpResponse.BodyHandlers.ofString());
        String code = find("[?&]code=([^&]+)", login.headers().firstValue("location").orElseThrow());
        Map<String, String> exchange = new LinkedHashMap<>(Map.of("grant_type", "authorization_code", "client_id", "payments-operator",
                "code", code, "redirect_uri", REDIRECT, "code_verifier", VERIFIER));
        HttpResponse<String> answer = HTTP.send(post(base + "/token", exchange).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(answer.statusCode()).as("token answer for " + person).isEqualTo(200);
        String jwt = JSON.readTree(answer.body()).path("access_token").asString();
        return JSON.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
    }

    /** The demo default in the realm file, for example {@code ${OPERATOR_MEI_PASSWORD:...}}. */
    private static String password(String person) {
        for (JsonNode u : realm.path("users")) {
            if (u.path("username").asString().equals(person)) {
                return find(":([^}]+)}", u.path("credentials").get(0).path("value").asString());
            }
        }
        throw new AssertionError("no demo user " + person);
    }

    /** The image the demo stack runs, so the test follows an upgrade. */
    private static String image() {
        try {
            return find("image: (quay\\.io/keycloak/keycloak:\\S+)", Files.readString(DEPLOY.resolve("compose.yml")));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static HttpRequest.Builder post(String url, Map<String, String> fields) {
        return HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(fields)));
    }

    private static String form(Map<String, String> fields) {
        return String.join("&", fields.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8)).toList());
    }

    private static String find(String regex, String text) {
        Matcher m = Pattern.compile(regex).matcher(text);
        assertThat(m.find()).as("match for " + regex).isTrue();
        return m.group(1);
    }
}
