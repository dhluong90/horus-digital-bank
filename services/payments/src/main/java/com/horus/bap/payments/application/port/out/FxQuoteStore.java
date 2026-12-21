package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.v2.FxQuote;
import java.time.Instant;
import java.util.Optional;

/** The firm FX quotes of M6 (#333). Every query carries the tenant. */
public interface FxQuoteStore {

    void insert(FxQuote quote);

    /**
     * Stores the quote only while the party holds fewer than {@code max} open quotes. The check and the insert are one step under a lock
     * on the party, so two quotes asked at once cannot both pass the ceiling. Call inside a transaction; false when the ceiling is reached.
     */
    boolean insertBelowCeiling(FxQuote quote, Instant now, int max);

    Optional<FxQuote> find(String tenantId, String quoteId);

    /** Locks the quote so two orders cannot take it at once. */
    Optional<FxQuote> findForUpdate(String tenantId, String quoteId);

    /** Marks the quote taken by the order; false when it was already taken (by this or any order). */
    boolean bind(String tenantId, String quoteId, String paymentId, Instant at);

    /** The quote the order took, if any. */
    Optional<FxQuote> findByPayment(String tenantId, String paymentId);

    /** Quotes of the party that no order has taken and that have not lapsed at {@code now}. */
    int countOpen(String tenantId, String partyId, Instant now);

    /** Drops quotes nobody took that lapsed before {@code before}. */
    int purgeLapsed(String tenantId, Instant before);
}
