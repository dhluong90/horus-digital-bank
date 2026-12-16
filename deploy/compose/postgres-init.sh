#!/bin/sh
# One database and one role per service, each with its own schema (no shared databases, non-negotiable 1).
set -eu
for svc in payments ledger payment_process customer iam core_acl payment_hub; do
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<SQL
CREATE ROLE ${svc} LOGIN PASSWORD '${SERVICE_DB_PASSWORD}';
CREATE DATABASE ${svc} OWNER ${svc};
SQL
done

# Customer ongoing re-screening (ADR-0012, V8 of services/customer). Roles are cluster-wide: every customer database in this
# cluster shares them. No role gets CREATEROLE. The service role `customer` is the migrator (Flyway, owns its database and schema);
# `customer_app` is the runtime role with DML only. The audit roles are NOLOGIN; the migrator may SET ROLE to the owner role
# during V8 only (it never inherits it), and the runtime role has no membership at all.
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres <<SQL
CREATE ROLE customer_audit_owner NOLOGIN;
CREATE ROLE customer_audit_reader NOLOGIN;
CREATE ROLE customer_app LOGIN PASSWORD '${SERVICE_DB_PASSWORD}';
GRANT customer_audit_owner TO customer WITH INHERIT FALSE, SET TRUE;
SQL
