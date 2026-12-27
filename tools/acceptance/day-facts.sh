#!/usr/bin/env bash
# After on-its-day.sh: what the databases say about its payments. Reads only. States, reason codes and dates, no names and no accounts.
cd "$(dirname "$0")/../.." || exit 1
q() { docker compose -f deploy/compose.yml exec -T postgres psql -U postgres -d "$1" -tAF ' | ' -c "$2" 2>&1 </dev/null; }
mine="between 3110 and 5400"
echo "== zone in the running service"; docker compose -f deploy/compose.yml exec -T payments env | grep -E '^PAYMENTS_(BUSINESS_ZONE|SCHEDULING_)' || echo "not set, so the default of the service"
echo "== orders in payments: id, minor units, status, reason, execution date asked for, business date, made, ended"
q payments "select payment_id, amount_minor, status, reason_code, to_jsonb(o)->>'requested_execution_date', business_date, created_at, completed_at from payments.pay_order o where amount_minor $mine and created_at > now() - interval '1 hour' order by created_at"
echo "== columns with a day in them"; q payments "select string_agg(column_name, ', ') from information_schema.columns where table_schema='payments' and table_name='pay_order' and (data_type = 'date' or column_name like '%sched%')"
echo "== events of these orders"
q payments "select e.created_at, e.event_type, e.event_key, e.published_at is not null as published from payments.pay_outbox e where created_at > now() - interval '1 hour' and (event_type like '%occurrence%' or event_type like '%instruction%' or event_key in (select payment_id from payments.pay_order where amount_minor $mine)) order by e.created_at"
echo "== plans"; q payments "select instruction_id, status, to_jsonb(s)->>'next_occurrence', to_jsonb(s)->>'next_run' from payments.pay_standing_instruction s where created_at > now() - interval '1 hour'"
echo "== repair cases"; q payments "select payment_id, kind, reason_code, status, opened_at from payments.pay_repair_case where amount_minor $mine and opened_at > now() - interval '1 hour'"
S="$(q payment_process "select table_schema from information_schema.tables where table_name='prc_payment_case' limit 1")"
echo "== payment process: cases"; q payment_process "select payment_id, amount_minor, status, reason_code, created_at, completed_at from $S.prc_payment_case where amount_minor $mine and created_at > now() - interval '1 hour' order by created_at"
echo "== payment process: starts of plan payments"; q payment_process "select occurrence, payment_id, claimed_at from $S.prc_occurrence_start order by claimed_at"
echo "== payment process: incidents"
q payment_process "select table_schema || '.' || table_name from information_schema.tables where table_type='BASE TABLE' and table_name like '%incident%'" | while read -r t; do
  echo "$t: $(q payment_process "select count(*) from $t") rows"
  q payment_process "select left(regexp_replace((to_jsonb(i) - 'payload' - 'variables' - 'stack_trace')::text, '\s+', ' ', 'g'), 500) from $t i limit 10" </dev/null
done
exit 0
