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
            "svc:payments.balances.read", "svc:payments.duplicate-check");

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
}
