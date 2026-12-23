#!/usr/bin/env bash
# DEV AND DEMO ONLY. Makes a throwaway CA and one certificate per service for the mTLS between services (#129).
# Output is git-ignored (deploy/compose/tls/): <service>/keystore.p12 (key + certificate), <service>/truststore.p12 (the CA only).
# The CA key stays in deploy/compose/tls/ca/ and is never mounted into a container. A bank issues its own certificates from its
# PKI or cert-manager; never use these outside a laptop.
#   tools/gen-dev-mtls-certs.sh           create what is missing (idempotent)
#   tools/gen-dev-mtls-certs.sh --force   remake the CA and every certificate (rotation: restart the services afterwards)
# Needs openssl and keytool.
# Services default to the five that take part; override with DEV_TLS_SERVICES="a b". Store password: MTLS_STORE_PASSWORD.
set -euo pipefail
cd "$(dirname "$0")/.."
root=deploy/compose/tls
services=${DEV_TLS_SERVICES:-"payments payment-process customer-bff payments-bff ledger"}
pass=${MTLS_STORE_PASSWORD:-horus-dev-mtls}
days=${DEV_TLS_DAYS:-365}

if [[ ${1:-} == "--force" ]]; then rm -rf "$root"; fi
mkdir -p "$root/ca"

if [[ ! -f $root/ca/ca.crt ]]; then
  openssl req -x509 -newkey rsa:3072 -nodes -days "$days" -subj "/O=HORUS dev/CN=HORUS dev mTLS CA" \
    -keyout "$root/ca/ca.key" -out "$root/ca/ca.crt" 2>/dev/null
  chmod 600 "$root/ca/ca.key"
  echo "created dev CA $root/ca/ca.crt"
fi

for s in $services; do
  d=$root/$s
  [[ -f $d/keystore.p12 && -f $d/truststore.p12 ]] && { echo "$s: certificate exists, left as it is"; continue; }
  mkdir -p "$d"
  tmp=$(mktemp -d)
  printf 'subjectAltName=DNS:%s,DNS:localhost\nextendedKeyUsage=serverAuth,clientAuth\nkeyUsage=digitalSignature,keyEncipherment\n' "$s" > "$tmp/ext"
  openssl req -newkey rsa:3072 -nodes -subj "/O=HORUS dev/CN=$s" -keyout "$tmp/k.key" -out "$tmp/k.csr" 2>/dev/null
  openssl x509 -req -in "$tmp/k.csr" -CA "$root/ca/ca.crt" -CAkey "$root/ca/ca.key" -CAcreateserial -CAserial "$tmp/ca.srl" \
    -days "$days" -extfile "$tmp/ext" -out "$tmp/k.crt" 2>/dev/null
  openssl pkcs12 -export -inkey "$tmp/k.key" -in "$tmp/k.crt" -certfile "$root/ca/ca.crt" -name "$s" -passout "pass:$pass" -out "$d/keystore.p12"
  # The trust store holds the CA only. Built with openssl so the script needs no JDK.
  # The trust store holds the CA only. keytool (any JDK, already needed to build) writes a store every JDK reads.
  keytool -importcert -noprompt -alias horus-dev-ca -file "$root/ca/ca.crt" -storetype PKCS12 -keystore "$d/truststore.p12" -storepass "$pass" >/dev/null 2>&1
  rm -rf "$tmp"
  chmod 755 "$d"; chmod 644 "$d"/*.p12   # the container user must read them; this is a laptop file
  echo "created $d (certificate for $s, valid $days days)"
done
chmod 755 "$root"
