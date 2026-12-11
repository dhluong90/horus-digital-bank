package com.horus.bap.customer.config;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Per-tenant secret keys for the NRIC fingerprint (HMAC-SHA256). A tenant without a key can never prove NRIC ownership
 * (the check answers no). Keys come from the environment or a secret store; they are never committed.
 *
 * @param keys tenant id to secret key; set {@code customer.nric.keys.<tenant>} from {@code CUSTOMER_NRIC_KEY_<TENANT>}
 */
@ConfigurationProperties("customer.nric")
public record NricProperties(Map<String, String> keys) {

    public NricProperties {
        keys = keys == null ? Map.of() : Map.copyOf(keys);
    }

    @Override
    public String toString() {
        return "NricProperties[tenants=" + keys.keySet() + "]";
    }
}
