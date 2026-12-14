package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import java.util.List;

/** Liens in the bank's core through {@code core-acl} (contract 1.2.0). Called outside any transaction. */
public interface CoreLiens {

    sealed interface PlaceOutcome permits Placed, Refused {
    }

    record Placed(String lienId) implements PlaceOutcome {
    }

    /** The core refused and placed nothing: {@code INSUFFICIENT_FUNDS}, or another core code such as CORE_ACCOUNT_RESTRICTED. */
    record Refused(String code) implements PlaceOutcome {
    }

    /** @param status ACTIVE, RELEASED or EXPIRED as the core reports it */
    record Lien(String lienId, String reference, Money amount, String status) {
        public boolean active() {
            return "ACTIVE".equals(status);
        }
    }

    /**
     * Places the lien with {@code idempotencyKey} and {@code reference = lockId}, so a retry finds the same lien. The lien carries the
     * release restriction {@code releaseRestriction}, which a later release must name.
     */
    PlaceOutcome place(String tenantId, String lockId, String accountId, Money amount, String releaseRestriction, String idempotencyKey);

    /**
     * Releases the lien, naming the restriction the caller says is met. The core cannot check how it was met, so the caller must have
     * proved and audited it first. A lien already released counts as done.
     *
     * @return false when the core says the lien is gone (expired)
     */
    boolean release(String tenantId, String lienId, String satisfiedRestriction);

    /** Every lien of the account, whatever its state. Throws {@link CoreAccounts.CoreUnavailable} when the core cannot answer. */
    List<Lien> list(String tenantId, String accountId);
}
