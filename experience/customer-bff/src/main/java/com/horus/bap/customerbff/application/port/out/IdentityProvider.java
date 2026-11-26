package com.horus.bap.customerbff.application.port.out;

import com.horus.bap.customerbff.domain.model.SignedInCustomer;
import java.time.Instant;

/** Signs a customer in with a username and password at the identity provider (Keycloak, realm horus-bank). */
public interface IdentityProvider {

    record Tokens(String accessToken, String refreshToken, Instant accessExpiresAt, SignedInCustomer customer) {
    }

    /** @throws InvalidCredentialsException when the provider refuses the username or password */
    Tokens authenticate(String username, String password);

    /** @return fresh tokens for the same customer; @throws InvalidCredentialsException when the refresh token is no longer accepted */
    Tokens refresh(String refreshToken);

    class InvalidCredentialsException extends RuntimeException {
        public InvalidCredentialsException() {
            super("The username or password is not right.");
        }
    }
}
