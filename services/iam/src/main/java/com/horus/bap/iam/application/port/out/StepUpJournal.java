package com.horus.bap.iam.application.port.out;

import com.horus.bap.iam.domain.model.StepUpAudit;

/** Writes the audit row and the matching domain event, in the caller's transaction. */
public interface StepUpJournal {

    void record(StepUpAudit audit);
}
