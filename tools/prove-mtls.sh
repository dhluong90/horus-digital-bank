#!/usr/bin/env bash
# Proves the service to service mTLS of the running compose stack (#129), from inside the containers. Prints PASS or FAIL per check.
#   tools/prove-mtls.sh
# Needs the stack from `make demo-up` and the dev certificates of tools/gen-dev-mtls-certs.sh. Exits 1 on the first failed check group.
set -uo pipefail
cd "$(dirname "$0")/.."
dc() { docker compose -f deploy/compose.yml -f deploy/compose.operator-port.yml "$@"; }
pass=${MTLS_STORE_PASSWORD:-horus-dev-mtls}
fail=0
check() { # <label> <expected regex> <actual>
  if grep -Eq "$2" <<<"$3"; then echo "PASS  $1"; else echo "FAIL  $1"; echo "      got: $(head -c 300 <<<"$3")"; fail=1; fi
}
# tls_call <from-service> <to-host:port>  <cert-mode: none|own|rogue>
tls_call() {
  dc exec -T "$1" sh -c '
    cd /tmp; P="'"$pass"'"
    openssl pkcs12 -in /run/horus/tls/truststore.p12 -nokeys -passin pass:$P -out ca.pem 2>/dev/null
    openssl pkcs12 -in /run/horus/tls/keystore.p12 -clcerts -nokeys -passin pass:$P -out own.pem 2>/dev/null
    openssl pkcs12 -in /run/horus/tls/keystore.p12 -nocerts -nodes -passin pass:$P -out own.key 2>/dev/null
    openssl req -x509 -newkey rsa:2048 -nodes -subj /CN=rogue -keyout rogue.key -out rogue.pem -days 1 2>/dev/null
    case "'"$3"'" in own) A="-cert own.pem -key own.key";; rogue) A="-cert rogue.pem -key rogue.key";; *) A="";; esac
    printf "GET /api/v1/ping HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n" |
      openssl s_client -connect '"$2"' -servername '"${2%%:*}"' -CAfile ca.pem -verify_return_error -quiet $A 2>&1 | grep -E "HTTP/1|alert|PEER_NOT_ALLOWED" | head -3
    rm -f own.key rogue.key' 2>&1
}
check "no client certificate is refused in the handshake"            "alert.*certificate required"  "$(tls_call payments-bff payments:8443 none)"
check "a self-signed certificate is refused in the handshake"        "alert.*(certificate unknown|bad certificate|unknown ca)"  "$(tls_call payments-bff payments:8443 rogue)"
check "payments-bff's own certificate reaches payments (401: token asked)" "HTTP/1.1 401"           "$(tls_call payments-bff payments:8443 own)"
check "customer-bff's certificate is CA-signed but not on payment-process's list (403)" "HTTP/1.1 403.*|PEER_NOT_ALLOWED" "$(tls_call customer-bff payment-process:8444 own)"
plain=$(dc exec -T customer-bff sh -c 'wget -S -q -O - http://payments:8082/actuator/health/readiness 2>&1 | head -5')
check "plain HTTP from a peer to the plain port of payments is refused (403)" "HTTP/1.1 403|PLAIN_PORT_RESTRICTED|403 Forbidden" "$plain"
plain2=$(dc exec -T payments-bff sh -c 'wget -S -q -O - http://payment-process:8081/actuator/health/readiness 2>&1 | head -5')
check "plain HTTP from a peer to the plain port of payment-process is refused (403)" "HTTP/1.1 403|PLAIN_PORT_RESTRICTED|403 Forbidden" "$plain2"
own=$(dc exec -T payments wget -q -O - http://localhost:8082/actuator/health/readiness 2>&1)
check "the container's own health check on loopback still works" "UP" "$own"
leaks=$(dc logs 2>&1 | grep -c -F "$pass")
check "no store password in the container logs (matches: $leaks)" "^0$" "$leaks"
exit $fail
