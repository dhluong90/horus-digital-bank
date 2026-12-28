package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ops.MatchEngine;
import com.horus.bap.payments.domain.model.ops.MatchItem;
import com.horus.bap.payments.domain.model.ops.MatchOutcome;
import com.horus.bap.payments.domain.model.ops.MatchRun;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface MatchStore {

    /** Our orders handed to the hub in [from, to), with their status now. */
    List<MatchEngine.Ours> ordersSubmitted(String tenantId, Instant from, Instant to);

    /** The open or latest repair case of each payment, to link a mismatch to it: payment id to case id. */
    java.util.Map<String, String> openRepairCases(String tenantId, List<String> paymentIds);

    /** The run of the same report (its last-change marker) over the same orders of ours (their fingerprint), if one is stored. */
    Optional<MatchRun> findByMarker(String tenantId, LocalDate day, String dayStatus, Instant lastChangeAt, String oursFingerprint);

    /** The hub's lines of the latest revision of the day, to mark what changed since; empty for the first run of the day. */
    Optional<MatchEngine.Prior> prior(String tenantId, LocalDate day);

    int nextRevision(String tenantId, LocalDate day);

    /** Stores the run and its items; false when a concurrent run stored the same report first. */
    boolean insertRun(MatchRun run, List<MatchItem> items);

    List<MatchRun> runs(String tenantId, LocalDate day, Instant afterAt, String afterId, int limit);

    Optional<MatchRun> findRun(String tenantId, String runId);

    List<MatchItem> items(String tenantId, String runId, MatchOutcome outcome, boolean needsWorkOnly, String afterId, int limit);

    Optional<MatchItem> findItem(String tenantId, String itemId);

    Optional<MatchItem> findItemForUpdate(String tenantId, String itemId);

    void linkItem(String tenantId, String itemId, String repairCaseId, String moneyCaseId);
}
