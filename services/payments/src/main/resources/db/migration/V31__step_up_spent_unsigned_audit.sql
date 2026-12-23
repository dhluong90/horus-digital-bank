-- #381 N1: a step-up spent at iam whose order was not signed leaves an audit row, so operations can explain
-- "I confirmed, nothing happened". Same table as the other control audits; forward-only.
ALTER TABLE pay_control_audit DROP CONSTRAINT pay_control_audit_control_kind_check;
ALTER TABLE pay_control_audit ADD CONSTRAINT pay_control_audit_control_kind_check
    CHECK (control_kind IN ('KILL_SWITCH', 'OPERATOR_BLOCK', 'BANK_LIMIT_CAP', 'PAYMENT_TYPE_SWITCH', 'STEP_UP_SPENT_UNSIGNED'));
