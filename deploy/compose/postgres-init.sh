#!/bin/sh
# One database and one role per service, each with its own schema (no shared databases, non-negotiable 1).
set -eu
for svc in payments ledger payment_process customer iam core_acl payment_hub; do
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<SQL
CREATE ROLE ${svc} LOGIN PASSWORD '${SERVICE_DB_PASSWORD}';
CREATE DATABASE ${svc} OWNER ${svc};
SQL
done
