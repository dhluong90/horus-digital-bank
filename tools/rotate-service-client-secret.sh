#!/usr/bin/env bash
# Rotates the secret of one Keycloak service client of the compose stack without refusing a call (#129). DEV AND DEMO ONLY: a bank does
# the same steps with its own Keycloak, secret store and rollout (docs/runbooks/rotate-service-secrets-and-certificates.md).
#   tools/rotate-service-client-secret.sh policy                 once per realm: keep the previous secret valid for 3 days after a new one
#   tools/rotate-service-client-secret.sh new <client>           make a new secret, write it to deploy/.env, keep the old one valid
#   tools/rotate-service-client-secret.sh check <client>         token request with the new and the previous secret (both must say 200)
#   tools/rotate-service-client-secret.sh verify <client>        after the caller was recreated: calls through the edge, and no login error in Keycloak's log
#   tools/rotate-service-client-secret.sh finish <client>        remove the previous secret (it then says 401)
#   tools/rotate-service-client-secret.sh rollback <client>      put the previous secret back (before or after finish)
# Clients: customer-bff-svc, payments-bff-svc, payment-process-svc, payments-svc. Keycloak must run with deploy/compose.rotation.yml.
set -euo pipefail
cd "$(dirname "$0")/.."
kc=${KEYCLOAK_URL:-http://localhost:8180}; realm=horus-bank; admin_pw=${KEYCLOAK_ADMIN_PASSWORD:-admin-demo}
env_file=deploy/.env

# client -> "ENV_VAR service-to-restart"
case ${2:-} in
  customer-bff-svc)    var=CUSTOMER_BFF_SVC_SECRET;   svc=customer-bff ;;
  payments-bff-svc)    var=PAYMENTS_BFF_SVC_SECRET;   svc=payments-bff ;;
  payment-process-svc) var=SERVICES_CLIENT_SECRET;    svc=payment-process ;;
  payments-svc)        var=PAYMENTS_SVC_SECRET;       svc=payments ;;
  *) [[ ${1:-} == policy ]] || { sed -n 2,12p "$0" | cut -c3-; exit 2; } ;;
esac
client=${2:-}

admin_token() {
  curl -fsS -d grant_type=password -d client_id=admin-cli -d username=admin -d "password=$admin_pw" "$kc/realms/master/protocol/openid-connect/token" | jq -r .access_token
}
api() { curl -fsS -H "Authorization: Bearer $(admin_token)" -H 'Content-Type: application/json' "$@"; }
cid() { api "$kc/admin/realms/$realm/clients?clientId=$client" | jq -r '.[0].id'; }
token_status() { curl -s -o /dev/null -w '%{http_code}' -d grant_type=client_credentials -d "client_id=$client" -d "client_secret=$1" "$kc/realms/$realm/protocol/openid-connect/token"; }
env_get() { sed -n "s/^$var=//p" "$env_file" 2>/dev/null | tail -1; }
env_set() { touch "$env_file"; grep -v "^$var=" "$env_file" > "$env_file.tmp" || true; echo "$var=$1" >> "$env_file.tmp"; mv "$env_file.tmp" "$env_file"; }
prev_file() { echo "deploy/.env.$var.previous"; }

case ${1:-} in
  policy)
    api -X PUT "$kc/admin/realms/$realm/client-policies/profiles" -d '{"profiles":[{"name":"service-secret-rotation","description":"A new secret keeps the previous one valid for 3 days","executors":[{"executor":"secret-rotation","configuration":{"expiration-period":31536000,"rotated-expiration-period":259200,"remaining-rotation-period":86400}}]}]}'
    api -X PUT "$kc/admin/realms/$realm/client-policies/policies" -d '{"policies":[{"name":"rotate-service-client-secrets","description":"Every confidential client","enabled":true,"conditions":[{"condition":"client-access-type","configuration":{"type":["confidential"]}}],"profiles":["service-secret-rotation"]}]}'
    echo "policy set: a new secret keeps the previous one valid for 3 days" ;;
  new)
    id=$(cid); current=$(api "$kc/admin/realms/$realm/clients/$id/client-secret" | jq -r .value)
    printf '%s' "$current" > "$(prev_file)"; chmod 600 "$(prev_file)"
    new=$(api -X POST "$kc/admin/realms/$realm/clients/$id/client-secret" | jq -r .value)
    env_set "$new"
    echo "$client: new secret made and written to $env_file ($var); the previous one is kept in $(prev_file) and stays valid."
    echo "next: docker compose -f deploy/compose.yml -f deploy/compose.operator-port.yml up -d --no-deps --force-recreate $svc" ;;
  check)
    id=$(cid); new=$(api "$kc/admin/realms/$realm/clients/$id/client-secret" | jq -r .value)
    prev=$(cat "$(prev_file)" 2>/dev/null || true)
    echo "new secret:      HTTP $(token_status "$new")"
    [[ -z $prev ]] || echo "previous secret: HTTP $(token_status "$prev")  (200 until you run finish)" ;;
  verify)
    edge=${EDGE_URL:-http://localhost:8080}; jar=$(mktemp); trap 'rm -f "$jar"' EXIT
    curl -fsS -c "$jar" -o /dev/null -H 'Content-Type: application/json' -d "{\"username\":\"satish\",\"password\":\"${DEMO_USER_PASSWORD:-Satish-demo-1}\"}" "$edge/v1/sessions"
    # customer-bff reads accounts with its own service token; payments-bff asks payment-process with its own: 422 is payment-process answering.
    echo "GET /v1/accounts (customer-bff-svc, then payments over mTLS): HTTP $(curl -s -b "$jar" -o /dev/null -w '%{http_code}' "$edge/v1/accounts")  (expect 200)"
    echo "GET /v1/payments/pmt_unknown (payments-bff-svc, payment-process over mTLS): HTTP $(curl -s -b "$jar" -o /dev/null -w '%{http_code}' "$edge/v1/payments/pmt_unknown")  (expect 422)"
    errors=$(docker compose -f deploy/compose.yml logs --since "${SINCE:-5m}" keycloak 2>&1 | grep -a 'CLIENT_LOGIN_ERROR' | grep -a -c "clientId=\"$client\"" || true)
    echo "Keycloak client login errors for $client in the last ${SINCE:-5m}: $errors  (expect 0)" ;;
  finish)
    id=$(cid); api -X DELETE "$kc/admin/realms/$realm/clients/$id/client-secret/rotated" >/dev/null
    echo "$client: previous secret removed" ;;
  rollback)
    id=$(cid); prev=$(cat "$(prev_file)" 2>/dev/null) || { echo "no previous secret saved in $(prev_file)" >&2; exit 1; }
    api -X PUT "$kc/admin/realms/$realm/clients/$id" -d "$(api "$kc/admin/realms/$realm/clients/$id" | jq --arg s "$prev" '.secret=$s')" >/dev/null
    env_set "$prev"
    echo "$client: previous secret is the secret again and in $env_file; recreate $svc: docker compose -f deploy/compose.yml -f deploy/compose.operator-port.yml up -d --no-deps --force-recreate $svc" ;;
  *) sed -n 2,12p "$0" | cut -c3-; exit 2 ;;
esac
