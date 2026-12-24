-- #650: a payment type can be stopped for more than one reason at a time (a fraud case and a maintenance window). pay_kill_switch keeps one
-- row for each type and is still all the order check reads. Everything here is added; no stored row changes.

-- The stops a resume request is meant to lift. Its approval is refused when the stops in force are others. A request made before this has
-- none, so it cannot lift a stop: send it back and ask again.
ALTER TABLE pay_kill_switch_change ADD COLUMN lifts text[] NOT NULL DEFAULT '{}';

-- Stops that still stand beside the newest one, which is the row in pay_kill_switch. Resuming the type removes them all.
CREATE TABLE pay_kill_switch_earlier_stop (
    tenant_id    text        NOT NULL,
    change_id    text        NOT NULL,
    payment_type text        NOT NULL,
    switch_off   boolean     NOT NULL DEFAULT true CHECK (switch_off),
    reason       text        NOT NULL,
    proposed_by  text        NOT NULL,
    approved_by  text        NOT NULL,
    approved_at  timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, change_id)
);

-- The stored switches an approval removed, each with its name, state, change id, reason and approver; apart from the free text of the reason.
ALTER TABLE pay_control_audit ADD COLUMN replaced_switches jsonb;

-- Rollback: the previous release runs on this schema as it is. A type stopped for two reasons then shows the newest one only.
-- When it resumes a type, it leaves the rows of pay_kill_switch_earlier_stop. The next release ignores them while the type runs. Only if that
-- release has also stopped the type again do they show as in force beside the new stop; one resume request then lifts them all.
