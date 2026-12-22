package com.horus.bap.commons.binding;

import java.util.Optional;

/**
 * Where the binding keys of a tenant come from. The keys live in the secret store, never in code, configuration or an image
 * ({@link FileCreditorKeys} reads a mounted secret). An empty answer means the digest cannot be made or checked: the caller answers
 * 503 and never falls back to a plain account binding.
 */
public interface CreditorKeys {

    /** The key a new order is bound with. */
    Optional<Key> active(String tenantId);

    /** The key of a given version, which may be retired but is still held for the orders that used it. */
    Optional<Key> find(String tenantId, String kid);

    /** No key is held: every digest is unavailable. */
    static CreditorKeys none() {
        return new CreditorKeys() {
            @Override
            public Optional<Key> active(String tenantId) {
                return Optional.empty();
            }

            @Override
            public Optional<Key> find(String tenantId, String kid) {
                return Optional.empty();
            }
        };
    }
}
