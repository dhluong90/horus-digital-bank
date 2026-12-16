package com.horus.bap.coreacl.application.port.out;

import com.horus.bap.coreacl.domain.model.CoreAccount;
import com.horus.bap.coreacl.domain.model.CoreBiller;
import com.horus.bap.coreacl.domain.model.CoreBillerFigures;
import com.horus.bap.coreacl.domain.model.CoreCapabilities;
import com.horus.bap.coreacl.domain.model.Hold;
import com.horus.bap.coreacl.domain.model.Lien;
import com.horus.bap.coreacl.domain.model.PlaceLien;
import com.horus.bap.coreacl.domain.model.ReleaseRestriction;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import com.horus.bap.coreacl.domain.model.EntryPage;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * One core family behind {@code core-acl} ({@code simulated} first). Calls may throw {@link CoreUnavailable} (nothing was
 * sent) or {@link CoreTimeout} (the outcome is not known). They are never made inside a database transaction (T-07).
 */
public interface CoreBackend {

    CoreCapabilities capabilities(String tenantId);

    Optional<CoreAccount> account(String tenantId, String accountId);

    /** The billers the processor serves; empty when it serves none. */
    List<CoreBiller> billers(String tenantId);

    /** The figures of one reference, or empty when the biller or the reference is unknown. The reference is personal data. */
    Optional<CoreBillerFigures> billerFigures(String tenantId, String billerCode, String reference);

    PlaceOutcome place(String tenantId, String key, PlaceHold request);

    /** Holds placed with this reference, newest first, whatever their state. */
    List<Hold> findHolds(String tenantId, String reference, int limit);

    ReleaseOutcome release(String tenantId, String holdId);

    LienPlaceOutcome placeLien(String tenantId, String key, PlaceLien request);

    /** Liens of the tenant, newest first; a null filter matches all. */
    List<Lien> findLiens(String tenantId, String accountId, String reference, int limit);

    /**
     * The account's entries, newest first by {@code postedAt} then {@code entryId}; empty when the account is unknown. The
     * cursor is the last entry of the previous page, passed as {@code afterPostedAt} and {@code afterEntryId}.
     */
    Optional<EntryPage> entries(String tenantId, String accountId, LocalDate from, LocalDate to, String reference,
                                Instant afterPostedAt, String afterEntryId, int limit);

    LienReleaseOutcome releaseLien(String tenantId, String lienId, ReleaseRestriction satisfied);

    sealed interface LienPlaceOutcome {
    }

    record LienPlaced(Lien lien) implements LienPlaceOutcome {
    }

    /** CORE_INSUFFICIENT_FUNDS, CORE_ACCOUNT_RESTRICTED or CORE_CURRENCY_MISMATCH. */
    record LienRefused(String code, String detail) implements LienPlaceOutcome {
    }

    record LienAccountUnknown() implements LienPlaceOutcome {
    }

    sealed interface LienReleaseOutcome {
    }

    record LienReleased(Lien lien, boolean alreadyReleased) implements LienReleaseOutcome {
    }

    /** The release did not name the restriction the lien carries. */
    record RestrictionNotMet(Lien lien) implements LienReleaseOutcome {
    }

    /** The lien has expired and cannot be released. */
    record LienNotReleasable(Lien lien) implements LienReleaseOutcome {
    }

    record LienUnknown() implements LienReleaseOutcome {
    }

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
