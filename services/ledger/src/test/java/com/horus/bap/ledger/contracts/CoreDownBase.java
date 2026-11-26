package com.horus.bap.ledger.contracts;

import org.junit.jupiter.api.BeforeEach;

/** Base for the contracts that describe the ledger while the bank core is down. Runs after {@link ContractBase#givenState()}. */
public abstract class CoreDownBase extends ContractBase {

    @BeforeEach
    void coreGoesDown() {
        core.down = true;
    }
}
