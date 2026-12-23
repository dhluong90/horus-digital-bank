#!/usr/bin/env bash
# Lists when each service certificate expires and fails when one is closer than WARN_DAYS (default 30). Run it from cron or CI.
#   tools/check-mtls-expiry.sh                          dev certificates in deploy/compose/tls/
#   tools/check-mtls-expiry.sh path/keystore.p12 ...    any PKCS12 key stores (a Kubernetes Secret saved to a file, see the runbook)
# Password: MTLS_STORE_PASSWORD (default: the dev password). Needs openssl.
set -euo pipefail
cd "$(dirname "$0")/.."
pass=${MTLS_STORE_PASSWORD:-horus-dev-mtls}
warn=${WARN_DAYS:-30}
files=("$@")
[[ ${#files[@]} -gt 0 ]] || files=(deploy/compose/tls/*/keystore.p12)
bad=0
for f in "${files[@]}"; do
  pem=$(openssl pkcs12 -in "$f" -clcerts -nokeys -passin "pass:$pass" 2>/dev/null) || { echo "UNREADABLE $f"; bad=1; continue; }
  end=$(openssl x509 -noout -enddate <<<"$pem" | sed 's/notAfter=//')
  if openssl x509 -noout -checkend $((warn * 86400)) <<<"$pem" >/dev/null; then echo "ok (more than $warn days) $f  until $end"
  else echo "EXPIRES SOON (within $warn days) $f  until $end"; bad=1; fi
done
exit $bad
