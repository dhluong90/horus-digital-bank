package com.horus.bap.ledger.application.port.out;

import com.horus.bap.ledger.domain.model.Account;
import com.horus.bap.ledger.domain.model.Hold;
import com.horus.bap.ledger.domain.model.HoldAuditEntry;
import com.horus.bap.ledger.domain.model.Journal;
import com.horus.bap.ledger.domain.model.PostingScheme;
import com.horus.bap.ledger.domain.model.TenantPolicy;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Persistence of accounts, holds and journals. Every method is scoped by tenant. */
public interface LedgerStore {

    List<Account> accountsOfParty(String tenantId, String partyId);

    Optional<Account> account(String tenantId, String accountId);

    void insertHold(Hold hold);

    Optional<Hold> hold(String tenantId, String holdId);

    Optional<Hold> holdByKey(String tenantId, String holdKey);

    List<Hold> expiredPlacedHolds(String tenantId, Instant now);

    void updateHoldStatus(Hold hold);

    void markHoldReviewedReleased(Hold hold);

    void extendHold(Hold hold);

    void insertHoldAudit(HoldAuditEntry entry);

    List<HoldAuditEntry> holdAudits(String tenantId, String holdId);

    /** Inserts the journal and its lines. */
    void insertJournal(Journal journal);

    Optional<Journal> journal(String tenantId, String journalId);

    Optional<Journal> journalOfHold(String tenantId, String holdId);

    /** Marks the journal POSTED and SYNCED and records the sync. */
    void markJournalPosted(Journal posted);

    Optional<TenantPolicy> tenantPolicy(String tenantId);

    void upsertTenantPolicy(TenantPolicy policy);

    List<PostingScheme> postingSchemes(String tenantId);

    Optional<PostingScheme> postingScheme(String tenantId, String scheme);

    void upsertPostingScheme(PostingScheme scheme);
}
