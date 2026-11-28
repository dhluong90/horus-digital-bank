ALTER TABLE led_journal
    ADD COLUMN posting_scheme text NOT NULL DEFAULT 'ONUS_TRANSFER';

ALTER TABLE led_journal_line
    ADD COLUMN gl_code text;

CREATE TABLE led_posting_scheme (
    tenant_id              text NOT NULL,
    scheme                 text NOT NULL,
    debit_gl_code          text NOT NULL,
    credit_gl_code         text NOT NULL,
    debit_core_account_id  text,
    credit_core_account_id text,
    PRIMARY KEY (tenant_id, scheme)
);

INSERT INTO led_posting_scheme (tenant_id, scheme, debit_gl_code, credit_gl_code, debit_core_account_id, credit_core_account_id) VALUES
    ('bank-a', 'ONUS_TRANSFER',   'L-2020', 'L-2020', NULL,        NULL),
    ('bank-a', 'ONUS_BILL',       'L-2020', 'L-2350', NULL,        'GL-L-2350'),
    ('bank-a', 'FAST_OUT',        'L-2020', 'L-2320', NULL,        'GL-L-2320'),
    ('bank-a', 'INBOUND_CREDIT',  'A-1230', 'L-2020', 'GL-A-1230', NULL),
    ('bank-a', 'UNAPPLIED',       'A-1230', 'L-2910', 'GL-A-1230', 'GL-L-2910'),
    ('bank-a', 'RETURN_CLEARING', 'L-2930', 'L-2020', 'GL-L-2930', NULL),
    ('bank-a', 'FEE',             'L-2020', 'R-4020', NULL,        'GL-R-4020'),
    ('bank-a', 'GST',             'L-2020', 'L-2410', NULL,        'GL-L-2410')
ON CONFLICT (tenant_id, scheme) DO NOTHING;
