ALTER TABLE prc_payment_case
    ADD COLUMN stage text NOT NULL DEFAULT 'INITIATED',
    ADD COLUMN profile_version integer NOT NULL DEFAULT 1,
    ADD COLUMN attempts text NOT NULL DEFAULT '{}',
    ADD COLUMN reservations text NOT NULL DEFAULT '{}',
    ADD COLUMN limit_result text NOT NULL DEFAULT '{}',
    ADD COLUMN reserve_result text NOT NULL DEFAULT '{}',
    ADD COLUMN screen_result text NOT NULL DEFAULT '{}';
