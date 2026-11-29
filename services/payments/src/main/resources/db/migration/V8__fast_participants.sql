-- Singapore FAST participant directory and account number formats (W13).
CREATE TABLE pay_fast_participant (
    bank_code            text    PRIMARY KEY,
    bank_name            text    NOT NULL,
    bic                  text    NOT NULL,
    account_format_regex text    NOT NULL,
    min_length           int     NOT NULL CHECK (min_length > 0),
    max_length           int     NOT NULL CHECK (max_length >= min_length),
    active               boolean NOT NULL DEFAULT true
);

INSERT INTO pay_fast_participant (bank_code, bank_name, bic, account_format_regex, min_length, max_length, active) VALUES
    ('DBSSSGSG',  'DBS Bank Ltd',                        'DBSSSGSG',  '^[0-9][0-9-]{7,14}[0-9]$',             9, 16, true),
    ('OCBCSGSG',  'OCBC Bank',                           'OCBCSGSG',  '^[0-9]{10,12}$',                       10, 12, true),
    ('UOVBSGSG',  'United Overseas Bank',                'UOVBSGSG',  '^[0-9]{10}$',                          10, 10, true),
    ('SCBLSGSG',  'Standard Chartered Bank (Singapore)', 'SCBLSGSG',  '^[0-9]{10,12}$',                       10, 12, true),
    ('HSBCSGSG',  'HSBC Bank (Singapore)',               'HSBCSGSG',  '^[0-9]{9,12}$',                         9, 12, true),
    ('CITISGSG',  'Citibank Singapore',                  'CITISGSG',  '^[0-9]{8,11}$',                         8, 11, true),
    ('MBBESGSG',  'Maybank Singapore',                   'MBBESGSG',  '^[0-9]{10,12}$',                       10, 12, true),
    ('HORUSSGSG', 'Horus Digital Bank',                  'HORUSSGSG', '^(acc_[0-9A-Z]{26}|[0-9]{10,14})$',    10, 30, true)
ON CONFLICT (bank_code) DO UPDATE SET
    bank_name            = EXCLUDED.bank_name,
    bic                  = EXCLUDED.bic,
    account_format_regex = EXCLUDED.account_format_regex,
    min_length           = EXCLUDED.min_length,
    max_length           = EXCLUDED.max_length,
    active               = EXCLUDED.active;
