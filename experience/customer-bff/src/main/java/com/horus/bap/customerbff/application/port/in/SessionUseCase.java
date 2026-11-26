package com.horus.bap.customerbff.application.port.in;

public interface SessionUseCase {

    record SignedIn(String sessionId, String displayName) {
    }

    SignedIn signIn(String username, String password);

    void signOut(String sessionId);
}
