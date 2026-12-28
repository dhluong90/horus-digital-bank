-- How long a payment waits for its customer to confirm it, and how that wait ended (#716, D-155): the list of payments to confirm reads it.
-- Forward-only and additive; rows written before stay without a wait and are not listed. Rollback:
-- DROP INDEX prc_step_up_requirement_wait; ALTER TABLE prc_step_up_requirement DROP COLUMN confirm_by, DROP COLUMN wait_state,
-- DROP COLUMN ended_at (the list is then empty; payments and their confirmation are not affected).
ALTER TABLE prc_step_up_requirement
    ADD COLUMN confirm_by timestamptz,
    ADD COLUMN wait_state text CHECK (wait_state IN ('WAITING', 'CONFIRMED', 'NOT_CONFIRMED', 'ENDED')),
    ADD COLUMN ended_at   timestamptz;
CREATE INDEX prc_step_up_requirement_wait ON prc_step_up_requirement (tenant_id, wait_state, confirm_by)
    WHERE wait_state IN ('WAITING', 'NOT_CONFIRMED');
