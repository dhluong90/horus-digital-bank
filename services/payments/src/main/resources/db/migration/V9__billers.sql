-- Registered billers and their ONUS or FAST settlement configuration (W14).
CREATE TABLE pay_biller (
    tenant_id             text NOT NULL,
    biller_code           text NOT NULL,
    biller_name           text NOT NULL,
    settlement_mode       text NOT NULL CHECK (settlement_mode IN ('ONUS', 'FAST')),
    settlement_account_id text NOT NULL,
    settlement_bank_code  text NOT NULL,
    reference_regex       text NOT NULL,
    status                text NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    PRIMARY KEY (tenant_id, biller_code)
);

INSERT INTO pay_biller (
    tenant_id, biller_code, biller_name, settlement_mode, settlement_account_id, settlement_bank_code, reference_regex, status
) VALUES
    ('bank-a', 'SP-SERVICES', 'SP Services Ltd',                       'ONUS', 'acc_01JD000000000000000000SP01', 'HORUSSGSG', '^[0-9]{10}$',      'ACTIVE'),
    ('bank-a', 'SINGTEL',     'Singtel Ltd',                           'FAST', '1234567890',                     'DBSSSGSG',  '^[A-Z0-9]{8,12}$', 'ACTIVE'),
    ('bank-a', 'IRAS',        'Inland Revenue Authority of Singapore', 'FAST', '601234567890',                   'OCBCSGSG',  '^[A-Z0-9]{10,16}$','ACTIVE')
ON CONFLICT (tenant_id, biller_code) DO UPDATE SET
    biller_name           = EXCLUDED.biller_name,
    settlement_mode       = EXCLUDED.settlement_mode,
    settlement_account_id = EXCLUDED.settlement_account_id,
    settlement_bank_code  = EXCLUDED.settlement_bank_code,
    reference_regex       = EXCLUDED.reference_regex,
    status                = EXCLUDED.status;
