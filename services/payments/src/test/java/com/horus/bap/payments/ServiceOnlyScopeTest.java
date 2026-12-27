package com.horus.bap.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code svc:payments.read} is the only control between "not found" and "owned by someone else" on the account facts
 * endpoint (#355 review). In the demo realm, only confidential service-account clients may hold it: no browser sign-in,
 * no password grant, no public client.
 */
class ServiceOnlyScopeTest {

    static final Path REALM = Path.of("../../deploy/keycloak/horus-bank-realm.json");
    static final List<String> SERVICE_SCOPES = List.of("svc:payments.read", "svc:payments.write", "svc:payments.proxy-record",
            "svc:payments.balances.read", "svc:payments.duplicate-check", "svc:payments.customer.read",
            "svc:payments.customer.write", "svc:payments.trace-write", "svc:payments.screening-exempt");

    @Test
    void onlyServiceClientsHoldThePaymentsServiceScopes() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        List<String> holders = new ArrayList<>();
        for (JsonNode client : realm.path("clients")) {
            List<String> scopes = new ArrayList<>();
            client.path("defaultClientScopes").forEach(s -> scopes.add(s.asString()));
            client.path("optionalClientScopes").forEach(s -> scopes.add(s.asString()));
            if (scopes.stream().noneMatch(SERVICE_SCOPES::contains)) {
                continue;
            }
            String id = client.path("clientId").asString();
            holders.add(id);
            assertThat(client.path("serviceAccountsEnabled").asBoolean(false)).as(id + " is a service account").isTrue();
            assertThat(client.path("publicClient").asBoolean(false)).as(id + " is confidential").isFalse();
            assertThat(client.path("standardFlowEnabled").asBoolean(true)).as(id + " has no browser sign-in").isFalse();
            assertThat(client.path("directAccessGrantsEnabled").asBoolean(true)).as(id + " has no password grant").isFalse();
            assertThat(client.path("implicitFlowEnabled").asBoolean(false)).as(id + " has no implicit flow").isFalse();
        }
        assertThat(holders).contains("payment-process-svc", "customer-bff-svc");
    }

    /** #303: the repeat lookup is for payment-process only; no BFF client may hold it. */
    @Test
    void onlyPaymentProcessHoldsTheDuplicateCheckScope() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        List<String> holders = new ArrayList<>();
        for (JsonNode client : realm.path("clients")) {
            for (String list : new String[] {"defaultClientScopes", "optionalClientScopes"}) {
                client.path(list).forEach(s -> {
                    if (s.asString().equals("svc:payments.duplicate-check")) {
                        holders.add(client.path("clientId").asString());
                    }
                });
            }
        }
        assertThat(holders).containsExactly("payment-process-svc");
    }

    /** #332: reporting a rule decision to the trace has its own narrow scope, held by the payment process only. */
    @Test
    void onlyPaymentProcessHoldsTheTraceWriteScope() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        List<String> holders = new ArrayList<>();
        for (JsonNode client : realm.path("clients")) {
            for (String list : new String[] {"defaultClientScopes", "optionalClientScopes"}) {
                client.path(list).forEach(s -> {
                    if (s.asString().equals("svc:payments.trace-write")) {
                        holders.add(client.path("clientId").asString());
                    }
                });
            }
        }
        assertThat(holders).containsExactly("payment-process-svc");
    }

    /** #309 (security review M1): recording a screening exemption is for payment-process only; payments-bff-svc and every other client lack the scope. */
    @Test
    void onlyPaymentProcessHoldsTheScreeningExemptScope() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        List<String> holders = new ArrayList<>();
        for (JsonNode client : realm.path("clients")) {
            for (String list : new String[] {"defaultClientScopes", "optionalClientScopes"}) {
                client.path(list).forEach(s -> {
                    if (s.asString().equals("svc:payments.screening-exempt")) {
                        holders.add(client.path("clientId").asString());
                    }
                });
            }
        }
        assertThat(holders).containsExactly("payment-process-svc");
    }

    /** #304 (D-101): release and cancel of a call-back hold are for the operator client only; no BFF, customer or service client may hold the scope. */
    @Test
    void onlyTheOperatorClientHoldsTheCallBackOpsScope() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        List<String> holders = new ArrayList<>();
        for (JsonNode client : realm.path("clients")) {
            for (String list : new String[] {"defaultClientScopes", "optionalClientScopes"}) {
                client.path(list).forEach(s -> {
                    if (s.asString().equals("svc:payments.callback-ops")) {
                        holders.add(client.path("clientId").asString());
                    }
                });
            }
        }
        assertThat(holders).containsExactly("payments-operator");
    }

    /** #319 (D-113, An M2): approving a recall has its own scope, held by the operator client only and mapped to the maker and checker roles (#665). */
    @Test
    void onlyTheOperatorClientHoldsTheRecallApproveScopeAndItIsMappedToMakerAndChecker() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        List<String> holders = new ArrayList<>();
        for (JsonNode client : realm.path("clients")) {
            for (String list : new String[] {"defaultClientScopes", "optionalClientScopes"}) {
                client.path(list).forEach(s -> {
                    if (s.asString().equals("svc:payments.recall-approve")) {
                        holders.add(client.path("clientId").asString());
                    }
                });
            }
        }
        assertThat(holders).containsExactly("payments-operator");
        List<String> roles = new ArrayList<>();
        realm.path("scopeMappings").forEach(m -> {
            if (m.path("clientScope").asString().equals("svc:payments.recall-approve")) {
                m.path("roles").forEach(r -> roles.add(r.asString()));
            }
        });
        assertThat(roles).containsExactlyInAnyOrder("payments-ops-maker", "payments-ops-checker");
        // The scope carries the linked-customer claim the four-eyes check reads, and every seeded operator has a value for it.
        List<String> claims = new ArrayList<>();
        realm.path("clientScopes").forEach(cs -> {
            if (cs.path("name").asString().equals("svc:payments.recall-approve")) {
                cs.path("protocolMappers").forEach(pm -> claims.add(pm.path("config").path("claim.name").asString()));
            }
        });
        assertThat(claims).contains("linked_customer_id");
        realm.path("users").forEach(u -> {
            boolean operator = false;
            for (JsonNode r : u.path("realmRoles")) {
                operator |= r.asString().equals("payments-operator");
            }
            if (operator) {
                assertThat(u.path("attributes").path("linked_customer_id").size()).as(u.path("username").asString()).isPositive();
            }
        });
    }

    /** #676 (D-149): the decision on a payment held for a check has its own scope, for the operator client and its makers and checkers only. */
    @Test
    void onlyTheOperatorClientHoldsTheHeldDecisionsScopeAndItIsMappedToMakerAndChecker() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        List<String> holders = new ArrayList<>();
        for (JsonNode client : realm.path("clients")) {
            for (String list : new String[] {"defaultClientScopes", "optionalClientScopes"}) {
                client.path(list).forEach(s -> {
                    if (s.asString().equals("svc:payments.held-decisions")) {
                        holders.add(client.path("clientId").asString());
                    }
                });
            }
        }
        assertThat(holders).containsExactly("payments-operator");
        List<String> roles = new ArrayList<>();
        realm.path("scopeMappings").forEach(m -> {
            if (m.path("clientScope").asString().equals("svc:payments.held-decisions")) {
                m.path("roles").forEach(r -> roles.add(r.asString()));
            }
        });
        assertThat(roles).containsExactlyInAnyOrder("payments-ops-maker", "payments-ops-checker");
        // The scope carries the linked-customer claim the check on the paying customer reads.
        List<String> claims = new ArrayList<>();
        realm.path("clientScopes").forEach(cs -> {
            if (cs.path("name").asString().equals("svc:payments.held-decisions")) {
                cs.path("protocolMappers").forEach(pm -> claims.add(pm.path("config").path("claim.name").asString()));
            }
        });
        assertThat(claims).contains("linked_customer_id");
    }

    /** #304 (D-101): the operator client signs a person in with auth code and PKCE, never a password, and the operator scopes are mapped to the maker and checker roles (#665). */
    @Test
    void operatorClientUsesPkceAndTheOperatorScopesAreMappedToMakerAndChecker() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        List<JsonNode> operators = new ArrayList<>();
        realm.path("clients").forEach(c -> {
            if (c.path("clientId").asString().equals("payments-operator")) {
                operators.add(c);
            }
        });
        assertThat(operators).hasSize(1);
        JsonNode client = operators.get(0);
        assertThat(client.path("standardFlowEnabled").asBoolean()).isTrue();
        assertThat(client.path("directAccessGrantsEnabled").asBoolean()).isFalse();
        assertThat(client.path("serviceAccountsEnabled").asBoolean()).isFalse();
        assertThat(client.path("attributes").path("pkce.code.challenge.method").asString()).isEqualTo("S256");
        for (String scope : new String[] {"svc:payments.callback-ops", "payments:operator"}) {
            List<String> roles = new ArrayList<>();
            realm.path("scopeMappings").forEach(m -> {
                if (m.path("clientScope").asString().equals(scope)) {
                    m.path("roles").forEach(r -> roles.add(r.asString()));
                }
            });
            assertThat(roles).as("roles mapped to " + scope).containsExactlyInAnyOrder("payments-ops-maker", "payments-ops-checker");
        }
        List<String> holders = new ArrayList<>();
        realm.path("users").forEach(u -> u.path("realmRoles").forEach(r -> {
            if (r.asString().startsWith("payments-op")) { // the operator role, and maker, checker and viewer (#665)
                holders.add(u.path("username").asString());
            }
        }));
        assertThat(holders).as("people with an operator role").contains("op-maker", "mei").doesNotContain("satish", "rohan");
    }

    /** #665: Mei, the viewer, reads and nothing else. Limits, switches, blocks, held payments and recalls belong to the maker and the checker. */
    @Test
    void aSeededViewerGetsNoScopeThatDecides() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        List<String> decides = List.of("payments:operator", "svc:payments.callback-ops", "svc:payments.recall-approve",
                "svc:payments.held-decisions");
        assertThat(operatorScopes(realm, "mei")).containsExactly("svc:payments.ops.read");
        for (String person : new String[] {"op-maker", "op-checker", "aisha", "daniel"}) {
            assertThat(operatorScopes(realm, person)).as(person).containsAll(decides);
        }
    }

    /** The mapped scopes of the operator client that this person's roles open, as Keycloak puts them in the token. */
    private static List<String> operatorScopes(JsonNode realm, String username) {
        List<String> roles = new ArrayList<>();
        realm.path("users").forEach(u -> {
            if (u.path("username").asString().equals(username)) {
                u.path("realmRoles").forEach(r -> roles.add(r.asString()));
            }
        });
        assertThat(roles).as("roles of " + username).isNotEmpty();
        List<String> scopes = new ArrayList<>();
        realm.path("scopeMappings").forEach(m -> {
            boolean open = false;
            for (JsonNode r : m.path("roles")) {
                open |= roles.contains(r.asString());
            }
            if (open && m.has("clientScope")) {
                scopes.add(m.path("clientScope").asString());
            }
        });
        return scopes;
    }

    /**
     * #381 S1 / #398: the token payments-svc sends to core-acl and payment-hub-acl carries no scope that reaches iam or names a
     * customer. Those scopes are optional, asked for only by the iam and customer token providers.
     */
    @Test
    void thePaymentsServiceDefaultTokenCarriesNoOnBehalfOrStepUpScope() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        JsonNode client = null;
        for (JsonNode c : realm.path("clients")) {
            if (c.path("clientId").asString().equals("payments-svc")) {
                client = c;
            }
        }
        assertThat(client).isNotNull();
        List<String> defaults = new ArrayList<>();
        client.path("defaultClientScopes").forEach(s -> defaults.add(s.asString()));
        List<String> optional = new ArrayList<>();
        client.path("optionalClientScopes").forEach(s -> optional.add(s.asString()));
        assertThat(defaults).doesNotContain("svc:on-behalf", "svc:iam.step-up.consume", "svc:iam.read", "svc:customer.read",
                "svc:customer.payee.first-payment");
        assertThat(defaults).contains("svc:core-acl.read", "svc:core-acl.write", "svc:payment-hub-acl.read", "svc:payment-hub-acl.write");
        assertThat(optional).containsExactlyInAnyOrder("svc:on-behalf", "svc:iam.step-up.consume", "svc:iam.read", "svc:customer.read",
                "svc:customer.payee.first-payment");
    }

    /**
     * #400: the payments BFF holds only the customer-facing scopes of payments. It holds neither {@code svc:payments.read}
     * (account facts, controls, bank limits) nor {@code svc:payments.write} (orders, controls, call-back holds), and it asks for
     * the duplicate-answer scope only when it exchanges a customer's token for that call.
     */
    @Test
    void thePaymentsBffHoldsOnlyTheCustomerFacingPaymentsScopes() throws Exception {
        JsonNode realm = JsonMapper.builder().build().readTree(Files.readString(REALM));
        JsonNode client = null;
        for (JsonNode c : realm.path("clients")) {
            if (c.path("clientId").asString().equals("payments-bff-svc")) {
                client = c;
            }
        }
        assertThat(client).isNotNull();
        List<String> defaults = new ArrayList<>();
        client.path("defaultClientScopes").forEach(s -> defaults.add(s.asString()));
        List<String> optional = new ArrayList<>();
        client.path("optionalClientScopes").forEach(s -> optional.add(s.asString()));
        assertThat(defaults).contains("svc:payments.customer.read", "svc:payments.customer.write", "svc:on-behalf", "svc:iam.write");
        assertThat(defaults).doesNotContain("svc:payments.read", "svc:payments.write", "svc:payments.duplicate-check",
                "svc:payments.balances.read", "svc:payment.duplicate-answer", "svc:iam.step-up.consume");
        assertThat(optional).contains("svc:payment.duplicate-answer", "svc:payment.start");
        assertThat(optional).doesNotContain("svc:payments.read", "svc:payments.write");
    }
}
