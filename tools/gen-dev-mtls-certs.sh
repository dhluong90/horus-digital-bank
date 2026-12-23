#!/usr/bin/env bash
# DEV AND DEMO ONLY. Makes a throwaway CA and one certificate per service for the mTLS between services (#129).
# Output is git-ignored (deploy/compose/tls/): <service>/keystore.p12 (key + certificate), <service>/password, <service>/truststore.p12 (the CA, and the
# previous CA while one is being replaced). The CA keys stay in deploy/compose/tls/ca/ and are never mounted into a container.
# A bank issues its own certificates from its PKI or cert-manager; never use these outside a laptop. Needs openssl and keytool.
# Every subject carries OU=DEV-ONLY: a service outside a dev, demo or simulator profile refuses a store holding one (#575).
#   tools/gen-dev-mtls-certs.sh                  create what is missing (idempotent)
#   tools/gen-dev-mtls-certs.sh --force          remake the CA and every certificate
#   tools/gen-dev-mtls-certs.sh --renew [svc..]  new certificate under the same CA for the named services (all when none named)
#   tools/gen-dev-mtls-certs.sh --new-ca         CA replacement step 1: make a second CA and trust both everywhere (leaves unchanged)
#   tools/gen-dev-mtls-certs.sh --promote        step 2: sign every certificate with the new CA; trust stores keep old and new
#   tools/gen-dev-mtls-certs.sh --drop-old       step 3: trust the new CA only
# After each step restart the services one at a time (docs/runbooks/rotate-service-secrets-and-certificates.md).
# Services default to the five that take part; override with DEV_TLS_SERVICES="a b". Store password: MTLS_STORE_PASSWORD.
set -euo pipefail
cd "$(dirname "$0")/.."
root=deploy/compose/tls
ca=$root/ca
services=${DEV_TLS_SERVICES:-"payments payment-process customer-bff payments-bff ledger"}
pass=${MTLS_STORE_PASSWORD:-horus-dev-mtls}
days=${DEV_TLS_DAYS:-365}
mode=${1:-}
for t in openssl keytool; do command -v "$t" >/dev/null || { echo "gen-dev-mtls-certs: $t not found on the PATH (keytool is part of the JDK)" >&2; exit 1; }; done

make_ca() { # <name>
  openssl req -x509 -newkey rsa:3072 -nodes -days "$days" -subj "/O=HORUS dev/OU=DEV-ONLY/CN=HORUS DEV-ONLY mTLS CA $(date +%Y%m%d%H%M%S)" \
    -keyout "$ca/$1.key" -out "$ca/$1.crt" 2>/dev/null
  chmod 600 "$ca/$1.key"
}

# trust_store <dir> <ca.crt>...  : a PKCS12 trust store holding exactly these CAs (keytool reads and writes it in every JDK)
trust_store() {
  local d=$1; shift; local n=0
  rm -f "$d/truststore.p12"
  for c in "$@"; do
    n=$((n + 1))
    keytool -importcert -noprompt -alias "horus-dev-ca-$n" -file "$c" -storetype PKCS12 -keystore "$d/truststore.p12" -storepass "$pass" >/dev/null 2>&1
  done
  chmod 644 "$d/truststore.p12"
}

# issue <service> <signer-name> : new key and certificate for the service, signed by $ca/<signer>.crt
issue() {
  local s=$1 signer=$2 d=$root/$1 tmp
  mkdir -p "$d"; tmp=$(mktemp -d)
  printf 'subjectAltName=DNS:%s,DNS:localhost\nextendedKeyUsage=serverAuth,clientAuth\nkeyUsage=digitalSignature,keyEncipherment\n' "$s" > "$tmp/ext"
  openssl req -newkey rsa:3072 -nodes -subj "/O=HORUS dev/OU=DEV-ONLY/CN=$s" -keyout "$tmp/k.key" -out "$tmp/k.csr" 2>/dev/null
  openssl x509 -req -in "$tmp/k.csr" -CA "$ca/$signer.crt" -CAkey "$ca/$signer.key" -CAcreateserial -CAserial "$tmp/ca.srl" \
    -days "$days" -extfile "$tmp/ext" -out "$tmp/k.crt" 2>/dev/null
  openssl pkcs12 -export -inkey "$tmp/k.key" -in "$tmp/k.crt" -certfile "$ca/$signer.crt" -name "$s" -passout "pass:$pass" -out "$d/keystore.p12"
  rm -rf "$tmp"
  printf '%s' "$pass" > "$d/password"   # read by the service from the mounted folder; never put in an environment variable
  chmod 755 "$d"; chmod 644 "$d/keystore.p12" "$d/password"   # the container user must read them; this is a laptop file
}

case $mode in
  --force) rm -rf "$root" ;;
esac
mkdir -p "$ca"

case $mode in
  ""|--force)
    if [[ ! -f $ca/ca.crt ]]; then make_ca ca; echo "created dev CA $ca/ca.crt"; fi
    for s in $services; do
      [[ -f $root/$s/keystore.p12 && -f $root/$s/truststore.p12 && -f $root/$s/password ]] && { echo "$s: certificate exists, left as it is"; continue; }
      issue "$s" ca; trust_store "$root/$s" "$ca/ca.crt"; echo "created $root/$s (certificate for $s, valid $days days)"
    done ;;
  --renew)
    shift; list=${*:-$services}
    for s in $list; do issue "$s" ca; echo "$s: new certificate, same CA; restart $s to use it"; done ;;
  --new-ca)
    [[ -f $ca/next.crt ]] && { echo "a new CA is already waiting ($ca/next.crt); run --promote" >&2; exit 1; }
    make_ca next
    for s in $services; do trust_store "$root/$s" "$ca/ca.crt" "$ca/next.crt"; done
    echo "step 1 done: every trust store holds the old and the new CA. Restart every service, one at a time." ;;
  --promote)
    [[ -f $ca/next.crt ]] || { echo "run --new-ca first" >&2; exit 1; }
    mv "$ca/ca.crt" "$ca/old.crt"; rm -f "$ca/ca.key"
    mv "$ca/next.crt" "$ca/ca.crt"; mv "$ca/next.key" "$ca/ca.key"
    for s in $services; do issue "$s" ca; trust_store "$root/$s" "$ca/ca.crt" "$ca/old.crt"; done
    echo "step 2 done: certificates signed by the new CA, trust stores hold both. Restart every service, one at a time." ;;
  --drop-old)
    [[ -f $ca/old.crt ]] || { echo "nothing to drop (no $ca/old.crt)" >&2; exit 1; }
    for s in $services; do trust_store "$root/$s" "$ca/ca.crt"; done
    rm -f "$ca/old.crt"
    echo "step 3 done: only the new CA is trusted. Restart every service, one at a time." ;;
  *) echo "unknown option $mode (see the header of this script)" >&2; exit 2 ;;
esac
chmod 755 "$root"
