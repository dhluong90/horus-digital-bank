package com.horus.bap.coreacl.application.port.in;

import com.horus.bap.coreacl.domain.model.CoreAccount;
import com.horus.bap.coreacl.domain.model.CoreBiller;
import com.horus.bap.coreacl.domain.model.CoreBillerFigures;
import com.horus.bap.coreacl.domain.model.Hold;
import com.horus.bap.coreacl.domain.model.Lien;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import com.horus.bap.coreacl.domain.model.PlaceLien;
import com.horus.bap.coreacl.domain.model.ReleaseRestriction;
import java.util.List;

/** The {@code /core/v1} operations. The tenant always comes from the caller's token. */
public interface CoreUseCase {

    CoreAccount account(String tenantId, String accountId);

    List<CoreBiller> billers(String tenantId);

    /** 404 CORE_BILLER_REFERENCE_NOT_FOUND for an unknown biller and an unknown reference alike. */
    CoreBillerFigures billerFigures(String tenantId, String billerCode, String reference);

    /** 201 with the new hold, or 200 with {@code replayed} for the stored hold of an earlier call with the same key. */
    HoldAnswer place(String tenantId, String key, PlaceHold request);

    List<Hold> findHolds(String tenantId, String reference, int limit);

    HoldAnswer release(String tenantId, String key, String holdId);

    /** 201 with the new lien, or 200 with {@code replayed}. */
    LienAnswer placeLien(String tenantId, String principal, String key, PlaceLien request);

    List<Lien> findLiens(String tenantId, String accountId, String reference, int limit);

    /** Releases the lien when {@code satisfied} is the restriction it was placed with, else 422 CORE_LIEN_RESTRICTION_NOT_MET. */
    LienAnswer releaseLien(String tenantId, String principal, String key, String lienId, ReleaseRestriction satisfied);

    record LienAnswer(int status, Lien lien, boolean replayed) {
    }

    record HoldAnswer(int status, Hold hold, boolean replayed) {
    }
}
