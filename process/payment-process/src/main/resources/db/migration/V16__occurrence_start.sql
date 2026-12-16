-- #312: which occurrence of a standing instruction already has a case, so an event delivered twice starts one payment.
-- Forward-only and additive. Rollback: DROP TABLE prc_occurrence_start (it holds only markers; payments refuses a duplicate occurrence itself).
CREATE TABLE prc_occurrence_start (
    tenant_id      text        NOT NULL,
    instruction_id text        NOT NULL,
    occurrence     integer     NOT NULL,
    payment_id     text,
    claimed_at     timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, instruction_id, occurrence)
);

-- Recovery: the party is kept so a claim whose start died can be taken over again (stale-claim sweep) and reported as missed if it cannot be.
ALTER TABLE prc_occurrence_start ADD COLUMN party_id text;
CREATE INDEX prc_occurrence_start_unstarted ON prc_occurrence_start (claimed_at) WHERE payment_id IS NULL;
