-- What the daily limit left for the customer, kept with the decision so the status can say it without asking again.
ALTER TABLE prc_payment_case
    ADD COLUMN limit_daily_minor bigint,
    ADD COLUMN limit_used_minor  bigint,
    ADD COLUMN limit_resets_at   timestamptz;
