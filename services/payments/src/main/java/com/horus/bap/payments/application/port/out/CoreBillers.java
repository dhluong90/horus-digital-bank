package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerFigures;
import java.util.List;
import java.util.Optional;

/**
 * The billers the card and loan processor serves and the figures it returns, through {@code core-acl} ({@code /core/v1/billers}).
 * Read only; called outside any transaction. Throws {@link CoreAccounts.CoreUnavailable} when the core cannot answer.
 */
public interface CoreBillers {

    /** A processor that serves no biller: the default where the bank has none. */
    CoreBillers NONE = new CoreBillers() {
        @Override
        public List<Biller> billers(String tenantId) {
            return List.of();
        }

        @Override
        public Optional<BillerFigures> figures(String tenantId, String billerCode, String reference) {
            return Optional.empty();
        }
    };

    List<Biller> billers(String tenantId);

    /** Empty when the biller or the reference is unknown to the processor. The reference is personal data: never log it. */
    Optional<BillerFigures> figures(String tenantId, String billerCode, String reference);
}
