package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.service.OverseasPolicy;
import com.horus.bap.payments.domain.model.v2.FxQuote;
import java.util.List;

/** The firm FX quote before an overseas payment is confirmed (M6, #333) and the corridors it can be asked for. */
public interface FxQuoteUseCase {

    /**
     * @param partyId       the customer; the debit account must be theirs
     * @param paymentType   the payment type of the profile, which fixes the route and the hub service level
     * @param country       ISO 3166 country of the beneficiary's account, which fixes the corridor
     * @param creditAmount  what the beneficiary is to receive, in the corridor's currency
     */
    record Ask(String tenantId, String partyId, String paymentType, String debtorAccountId, String country, Money creditAmount) {
    }

    /** One quote call; each call mints a new quote and the earlier one stays good until it lapses or an order takes it. */
    FxQuote quote(Ask ask);

    /** The corridors the bank profile offers: what a customer may choose, the cap, the fields and the purposes of each route. */
    List<OverseasPolicy.Corridor> corridors();
}
