package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ControlAuditEntry;
import com.horus.bap.payments.domain.model.PaymentBlock;
import com.horus.bap.payments.domain.model.PaymentControl;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ControlStore {

    Optional<PaymentControl> findControl(String tenantId, String partyId);

    Optional<PaymentControl> findControlForUpdate(String tenantId, String partyId);

    boolean upsertControl(PaymentControl control, long expectedVersion);

    /** The time by the database clock, which every replica shares. */
    Instant now();

    /** Until the transaction ends, a second block request for the same customer waits here. */
    void lockBlocksOf(String tenantId, String partyId);

    void insertBlock(PaymentBlock block);

    Optional<PaymentBlock> findBlock(String tenantId, String blockId);

    Optional<PaymentBlock> findBlockForUpdate(String tenantId, String blockId);

    boolean updateBlock(PaymentBlock updated, long expectedVersion);

    List<PaymentBlock> findEffectiveCandidateBlocks(String tenantId, String partyId);

    List<PaymentBlock> findLapsingBlocksForUpdate(String tenantId, Instant now);

    List<PaymentBlock> listBlocks(String tenantId, String partyId);

    void insertAudit(ControlAuditEntry entry);

    List<ControlAuditEntry> listAudit(String tenantId, String partyId, int limit);
}
