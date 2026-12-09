package com.horus.bap.coreacl.application.port.out;

import com.horus.bap.coreacl.domain.model.CoreAccount;
import com.horus.bap.coreacl.domain.model.CoreCapabilities;
import com.horus.bap.coreacl.domain.model.Hold;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import java.util.List;
import java.util.Optional;

/**
 * One core family behind {@code core-acl} ({@code simulated} first). Calls may throw {@link CoreUnavailable} (nothing was
 * sent) or {@link CoreTimeout} (the outcome is not known). They are never made inside a database transaction (T-07).
 */
public interface CoreBackend {

    CoreCapabilities capabilities(String tenantId);

    Optional<CoreAccount> account(String tenantId, String accountId);

    PlaceOutcome place(String tenantId, String key, PlaceHold request);

    /** Holds placed with this reference, newest first, whatever their state. */
    List<Hold> findHolds(String tenantId, String reference, int limit);

    ReleaseOutcome release(String tenantId, String holdId);

    sealed interface PlaceOutcome {
    }

    record Placed(Hold hold) implements PlaceOutcome {
    }

    /** The core refused: CORE_INSUFFICIENT_FUNDS, CORE_ACCOUNT_RESTRICTED or CORE_CURRENCY_MISMATCH. */
    record Refused(String code, String detail) implements PlaceOutcome {
    }

    record AccountUnknown() implements PlaceOutcome {
    }

    sealed interface ReleaseOutcome {
    }

    /** Released now, or already released before ({@code alreadyReleased}). */
    record Released(Hold hold, boolean alreadyReleased) implements ReleaseOutcome {
    }

    /** The hold was consumed by the core's debit or expired; it cannot be released. */
    record NotReleasable(Hold hold) implements ReleaseOutcome {
    }

    record HoldUnknown() implements ReleaseOutcome {
    }

    final class CoreUnavailable extends RuntimeException {
        public CoreUnavailable(String message) {
            super(message);
        }
    }

    final class CoreTimeout extends RuntimeException {
        public CoreTimeout(String message) {
            super(message);
        }
    }
}
