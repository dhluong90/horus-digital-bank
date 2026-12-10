-- Own-bank account numbers are the core's account ids (#393), for example 100-200001-1. Keeps the older forms.
-- Forward-only data change; rollback is re-running V8's value for HORUSSGSG.
UPDATE pay_fast_participant
SET account_format_regex = '^(acc_[0-9A-Z]{26}|[0-9]{10,14}|[0-9]{3}-[0-9]{6}-[0-9])$'
WHERE bank_code = 'HORUSSGSG';
