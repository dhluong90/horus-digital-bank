package com.horus.bap.iam.contracts;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The payments operations roles of the iam contract (D-124, D-128) and the demo realm say the same thing: each role is a realm role, each
 * scope is a client scope of the operator client, and a scope is mapped to exactly the roles whose catalogue entry lists it. A viewer has
 * no way to hold the maker or checker scope.
 */
class OperatorRolesRealmTest {

    private static final Pattern ROLE = Pattern.compile("- name: (payments-ops-[a-z]+)\\s+scopes: \\[([^\\]]*)]");

    static Map<String, List<String>> catalogue() throws Exception {
        String yaml = Files.readString(Path.of("api/openapi.yaml"));
        Map<String, List<String>> out = new LinkedHashMap<>();
        Matcher m = ROLE.matcher(yaml);
        while (m.find()) {
            out.put(m.group(1), List.of(m.group(2).split("\\s*,\\s*")));
        }
        return out;
    }

    @Test
    void theRealmGrantsEachScopeToTheRolesTheContractNames() throws Exception {
        Map<String, List<String>> roles = catalogue();
        assertThat(roles.keySet()).containsExactly("payments-ops-maker", "payments-ops-checker", "payments-ops-viewer");
        JsonNode realm = new ObjectMapper().readTree(Files.readString(Path.of("../../deploy/keycloak/horus-bank-realm.json")));

        TreeSet<String> realmRoles = new TreeSet<>();
        realm.get("roles").get("realm").forEach(r -> realmRoles.add(r.get("name").asString()));
        assertThat(realmRoles).containsAll(roles.keySet());

        TreeSet<String> clientScopes = new TreeSet<>();
        realm.get("clientScopes").forEach(s -> clientScopes.add(s.get("name").asString()));
        Map<String, TreeSet<String>> mapped = new LinkedHashMap<>();
        realm.get("scopeMappings").forEach(sm -> {
            if (!sm.has("clientScope")) {
                return; // a role mapped on a client itself opens no scope
            }
            TreeSet<String> rs = new TreeSet<>();
            sm.get("roles").forEach(r -> rs.add(r.asString()));
            mapped.put(sm.get("clientScope").asString(), rs);
        });

        TreeSet<String> scopes = new TreeSet<>();
        roles.values().forEach(scopes::addAll);
        for (String scope : scopes) {
            TreeSet<String> expected = new TreeSet<>();
            roles.forEach((role, list) -> {
                if (list.contains(scope)) {
                    expected.add(role);
                }
            });
            assertThat(clientScopes).as("client scope " + scope).contains(scope);
            assertThat(mapped.get(scope)).as("roles mapped to " + scope).isEqualTo(expected);
        }
        // The operator client carries every scope by default; a person gets one only through a role.
        JsonNode operator = null;
        for (JsonNode c : realm.get("clients")) {
            if ("payments-operator".equals(c.get("clientId").asString())) {
                operator = c;
            }
        }
        assertThat(operator).isNotNull();
        TreeSet<String> defaults = new TreeSet<>();
        operator.get("defaultClientScopes").forEach(s -> defaults.add(s.asString()));
        assertThat(defaults).containsAll(scopes);
    }
}
