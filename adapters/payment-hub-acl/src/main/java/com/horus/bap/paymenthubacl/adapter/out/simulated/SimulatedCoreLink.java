package com.horus.bap.paymenthubacl.adapter.out.simulated;

import com.horus.bap.commons.money.Money;

/**
 * How the simulated hub shares one set of books with the simulated core (#348). With the link on, the hub checks the
 * debtor's available balance in the core before it acknowledges a submission (pattern A, D-080), books a settled payment
 * as a debit keyed by its hub reference, and books a return or an inbound credit as a credit keyed by its own reference.
 * The core books each reference once, so a retried booking never moves money twice.
 *
 * <p>The link goes through the core simulator's control API, never a shared database: each ACL keeps its own schema and
 * serves only its own contract. It is a simulator-only setting; no bank profile selects it. The default, {@link #OFF},
 * leaves the hub as it was: no funds check and no booking.
 */
public interface SimulatedCoreLink {

    /** The link that is off: every check is {@link NotChecked} and nothing is booked. */
    SimulatedCoreLink OFF = new SimulatedCoreLink() {
        @Override
        public FundsCheck checkFunds(String tenantId, String accountId, Money amount) {
            return new NotChecked("the core link is off");
        }

        @Override
        public void debit(String tenantId, String accountId, Money amount, String reference, String holdId) {
        }

        @Override
        public void credit(String tenantId, String accountId, Money amount, String reference) {
        }

        @Override
        public void advanceClock(String tenantId, java.time.Duration by) {
        }
    };

    /** Reads the account in the core and says whether it can pay {@code amount} now. Never throws for a refusal. */
    FundsCheck checkFunds(String tenantId, String accountId, Money amount);

    /**
     * Whether the core knows {@code accountId} and holds it in {@code currency}, asked before the hub accepts a transfer to an account
     * at this bank (#591, #602). The default, for a link that cannot ask, is {@link AccountCheck#KNOWN}.
     */
    default AccountCheck checkAccount(String tenantId, String accountId, String currency) {
        return AccountCheck.KNOWN;
    }

    /** Books a settled payment once; {@code holdId}, when given, is the channel hold the debit consumes. Throws if not booked. */
    void debit(String tenantId, String accountId, Money amount, String reference, String holdId);

    /** Books a return or an inbound credit once. Throws if not booked. */
    void credit(String tenantId, String accountId, Money amount, String reference);

    /** Moves the simulated core's clock, and so its business date, forward by the same duration as the hub's (#353). Throws if it cannot. */
    void advanceClock(String tenantId, java.time.Duration by);

    /**
     * What the core records beside a booking, for the entries it later lists (#322): the type, the other party's name and our
     * end-to-end id. Every field may be null.
     */
    record EntryDetail(String entryType, String counterpartyName, String endToEndId) {
    }

    /** As {@link #debit}, with the detail of the entry; a link that does not take the detail books without it. */
    default void debit(String tenantId, String accountId, Money amount, String reference, String holdId, EntryDetail detail) {
        debit(tenantId, accountId, amount, reference, holdId);
    }

    /** As {@link #credit}, with the detail of the entry. */
    default void credit(String tenantId, String accountId, Money amount, String reference, EntryDetail detail) {
        credit(tenantId, accountId, amount, reference);
    }

    /** The answer of an account check: the core knows the account, does not know it, holds it in another currency, or could not be asked. */
    enum AccountCheck { KNOWN, UNKNOWN, OTHER_CURRENCY, UNREACHABLE }

    /** The answer of a funds check. */
    sealed interface FundsCheck permits Sufficient, Insufficient, Blocked, NotChecked, CoreUnreachable {
    }

    /** The available balance covers the amount. */
    record Sufficient() implements FundsCheck {
    }

    /** The available balance (balance less holds and liens) is short: the hub refuses with AM04. */
    record Insufficient(long availableMinor) implements FundsCheck {
    }

    /** The account is not active or blocks debits: the hub refuses with AC06. */
    record Blocked(String status) implements FundsCheck {
    }

    /** The core does not know the account, or the link is off: the hub goes on as it would without the link. */
    record NotChecked(String why) implements FundsCheck {
    }

    /** The core could not be asked: the hub answers unavailable rather than send unchecked money. */
    record CoreUnreachable(String why) implements FundsCheck {
    }
}
