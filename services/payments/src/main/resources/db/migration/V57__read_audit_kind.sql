-- #717: the read trail says what was read. Existing rows are reads of the registered name. Additive. Rollback: ALTER TABLE pay_registered_name_read_audit DROP COLUMN kind
ALTER TABLE pay_registered_name_read_audit ADD COLUMN kind text NOT NULL DEFAULT 'REGISTERED_NAME';
