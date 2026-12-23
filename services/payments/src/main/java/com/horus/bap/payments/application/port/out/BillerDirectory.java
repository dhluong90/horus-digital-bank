package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerStatus;
import java.util.List;
import java.util.Optional;

/**
 * Every biller a customer can pay: the bank's own directory ({@link BillerStore}) and the ones the card or loan processor serves
 * ({@link CoreBillers}). A biller is found by its code only; where it settles is the biller's own record.
 */
public interface BillerDirectory {

    /** The own directory only: no biller, so a test of an unrelated type needs no directory. */
    BillerDirectory NONE = new BillerDirectory() {
        @Override
        public List<Biller> list(String tenantId, BillerStatus status) {
            return List.of();
        }

        @Override
        public Optional<Biller> find(String tenantId, String billerCode) {
            return Optional.empty();
        }
    };

    /** Own billers first; a processor that cannot answer leaves its billers out of the list rather than failing it. */
    List<Biller> list(String tenantId, BillerStatus status);

    /** Throws {@link CoreAccounts.CoreUnavailable} when the biller is not in the own directory and the processor cannot answer. */
    Optional<Biller> find(String tenantId, String billerCode);
}
