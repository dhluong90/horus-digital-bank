-- Demo seed of payments operations (tenant bank-a, #328 to #330). Repeatable and idempotent. Demo only: wired through SPRING_FLYWAY_LOCATIONS.
--
-- The story: Tan Wei Ming (C-1001) paid SGD 250.00. The hub did not answer in time, so the order is UNKNOWN and sits in the repair queue.
-- The hub's report says it settled (HUB-DEMO-1). Aisha (maker) checks the hub and prepares "settled"; Daniel (checker) approves. The match run
-- below shows the same difference (hub settled, ours unknown) and a second order only the hub holds (HUB-DEMO-2), which becomes a money case.

INSERT INTO pay_order (tenant_id, payment_id, payment_type, party_id, debtor_account_id, creditor_account_id, amount_minor, currency,
                       end_to_end_id, uetr, status, business_date, created_at, api_version, debtor_name, creditor_display_name,
                       submission_state, service_level, submitted_at, status_at, updated_at, hub_pending)
VALUES ('bank-a', 'pmt_01JD0000000000000000SEED01', 'SG_FAST_ACCOUNT', 'C-1001', '100-200001-1', '0123456789', 25000, 'SGD',
        'E2E01JD0000000000000000SEED', '7c9e6679-7425-40de-944b-e07fc1f90a01', 'UNKNOWN', current_date, now() - interval '3 hours', 2,
        'Tan Wei Ming', 'Lim Mei Ling', 'UNCONFIRMED', 'INSTANT', now() - interval '3 hours', now() - interval '2 hours',
        now() - interval '2 hours', false)
ON CONFLICT (tenant_id, payment_id) DO NOTHING;

INSERT INTO pay_rule_decision (tenant_id, decision_id, payment_id, decision_key, stage, rule_set, rule_set_version, rule_id, outcome, summary,
                               published_at, decided_at)
VALUES ('bank-a', 'rdc_01JD0000000000000000SEED01', 'pmt_01JD0000000000000000SEED01', 'screening-1', 'SCREENING', 'payment-screening', 7,
        'R-12', 'PASS', 'No name match above the review threshold', now() - interval '30 days', now() - interval '3 hours'),
       ('bank-a', 'rdc_01JD0000000000000000SEED02', 'pmt_01JD0000000000000000SEED01', 'limits-1', 'LIMITS', 'payment-limits', 4,
        'R-03', 'WITHIN_LIMIT', 'Daily total within the bank cap', now() - interval '12 days', now() - interval '3 hours')
ON CONFLICT (tenant_id, payment_id, decision_key) DO NOTHING;

INSERT INTO pay_repair_case (tenant_id, case_id, payment_id, kind, reason_code, reason_text, status, currency, amount_minor, opened_at)
VALUES ('bank-a', 'rpr_01JD0000000000000000SEED01', 'pmt_01JD0000000000000000SEED01', 'UNKNOWN_OUTCOME', 'OUTCOME_UNKNOWN',
        'The hub did not answer the submission; the outcome is not known.', 'OPEN', 'SGD', 25000, now() - interval '2 hours')
ON CONFLICT (tenant_id, case_id) DO NOTHING;

INSERT INTO pay_repair_audit (tenant_id, audit_id, case_id, payment_id, action, actor, actor_name, actor_role, detail, at)
VALUES ('bank-a', 'rau_01JD0000000000000000SEED01', 'rpr_01JD0000000000000000SEED01', 'pmt_01JD0000000000000000SEED01', 'OPENED',
        'system', 'system', 'SYSTEM', 'UNKNOWN_OUTCOME: OUTCOME_UNKNOWN', now() - interval '2 hours')
ON CONFLICT (tenant_id, audit_id) DO NOTHING;

INSERT INTO pay_match_run (tenant_id, run_id, business_date, revision, day_status, cut_off_at, last_change_at, snapshot_id, generated_at,
                           our_count, hub_count, matched, mismatched, hub_only, ours_only_exceptions, ours_only_pending, totals_agree,
                           hub_totals, our_totals, started_by, created_at)
VALUES ('bank-a', 'mrn_01JD0000000000000000SEED01', current_date, 1, 'OPEN', NULL, now() - interval '1 hour', 'seed-snapshot', now() - interval '1 hour',
        1, 2, 0, 1, 1, 0, 0, true,
        '{"IN_FLIGHT":{"count":0,"minorByCurrency":{}},"REJECTED":{"count":0,"minorByCurrency":{}},"RETURNED":{"count":0,"minorByCurrency":{}},"SETTLED":{"count":2,"minorByCurrency":{"SGD":33000}}}',
        '{"IN_FLIGHT":{"count":0,"minorByCurrency":{}},"REJECTED":{"count":0,"minorByCurrency":{}},"RETURNED":{"count":0,"minorByCurrency":{}},"SETTLED":{"count":0,"minorByCurrency":{}},"UNKNOWN":{"count":1,"minorByCurrency":{"SGD":25000}}}',
        'aisha', now() - interval '1 hour')
ON CONFLICT DO NOTHING;

INSERT INTO pay_match_item (tenant_id, item_id, run_id, outcome, payment_id, end_to_end_id, hub_reference, our_status, our_class, hub_status,
                            hub_class, currency, amount_minor, hub_status_at, classification, detail, repair_case_id, money_case_id, needs_work)
VALUES ('bank-a', 'mit_01JD0000000000000000SEED01', 'mrn_01JD0000000000000000SEED01', 'MISMATCH', 'pmt_01JD0000000000000000SEED01',
        'E2E01JD0000000000000000SEED', 'HUB-DEMO-1', 'UNKNOWN', 'UNKNOWN', 'ACSC', 'SETTLED', 'SGD', 25000, now() - interval '90 minutes', NULL,
        'The hub holds this order as ACSC; we do not know what became of it.', 'rpr_01JD0000000000000000SEED01', NULL, true),
       ('bank-a', 'mit_01JD0000000000000000SEED02', 'mrn_01JD0000000000000000SEED01', 'HUB_ONLY', NULL,
        'E2E-DEMO-HUB-ONLY', 'HUB-DEMO-2', NULL, NULL, 'ACSC', 'SETTLED', 'SGD', 8000, now() - interval '80 minutes', NULL,
        'The hub holds an order we have no record of.', NULL, NULL, true)
ON CONFLICT (tenant_id, item_id) DO NOTHING;
