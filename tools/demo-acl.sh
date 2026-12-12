#!/usr/bin/env bash
# The simulated core and hub behind core-acl and payment-hub-acl (#269), driven through their contracts and control APIs.
#   hold:  place a channel hold on Satish's account, replay it, release it
#   hub:   a payment that settles, one the hub rejects (AM04), one whose final status is lost and recovered by query,
#          and one held PDNG in an end-of-day window that settles when the window closes
# Needs `make demo` running (ports 8091, 8092 and Keycloak on 8180), curl and jq.
set -euo pipefail
kc="${KEYCLOAK_URL:-http://localhost:8180}"
core="${CORE_ACL_URL:-http://localhost:8091}"
hub="${PAYMENT_HUB_ACL_URL:-http://localhost:8092}"
fail() { echo "FAIL: $*" >&2; exit 1; }

token="$(curl -sS -d grant_type=client_credentials -d client_id=acl-demo -d "client_secret=${ACL_DEMO_CLIENT_SECRET:-horus-acl-demo}" \
  "$kc/realms/horus-bank/protocol/openid-connect/token" | jq -r .access_token)"
[[ -n "$token" && "$token" != null ]] || fail "no token for client acl-demo"
call() { curl -sS -H "Authorization: Bearer $token" -H 'Content-Type: application/json' "$@"; }
run="$(date +%s)"

# 1. A channel hold on Satish's Everyday account (SGD 5,000.00).
pid="pmt_DEMO${run}"
body="{\"accountId\":\"100-200001-1\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12500},\"reference\":\"$pid\"}"
hold="$(call -H "Idempotency-Key: $pid:hold" -d "$body" "$core/core/v1/holds")"
hid="$(echo "$hold" | jq -r .holdId)"; [[ "$hid" == HLD-* ]] || fail "no hold: $hold"
echo "OK: hold $hid placed for SGD 125.00"
[[ "$(call -H "Idempotency-Key: $pid:hold" -d "$body" "$core/core/v1/holds" | jq -r .holdId)" == "$hid" ]] && echo "OK: replay returns the same hold"
echo "    available balance now $(call "$core/core/v1/accounts/100-200001-1" | jq -r .availableBalance.amountMinor) (minor units)"
[[ "$(call -X POST -H "Idempotency-Key: $pid:release" "$core/core/v1/holds/$hid:release" | jq -r .status)" == RELEASED ]] && echo "OK: hold released"

order() { # e2e
  printf '{"paymentId":"%s","endToEndId":"%s","uetr":"%s","serviceLevel":"INSTANT","amount":{"currency":"SGD","amountMinor":12500},"validUntil":"%s","debtor":{"accountId":"100-200001-1","name":"Satish Kumar"},"creditor":{"kind":"ACCOUNT","accountId":"200-100777-3","bankCode":"DBSSSGSG","name":"Tan Mei Ling"}}' \
    "pmt_$1" "$1" "$(uuidgen | tr 'A-Z' 'a-z')" "$(date -u -v+60S +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -d '+60 seconds' +%Y-%m-%dT%H:%M:%SZ)"
}
submit() { call -H "Idempotency-Key: pmt_$1" -d "$(order "$1")" "$hub/hub/v1/payment-orders"; }
script() { call -o /dev/null -w '%{http_code}' -d "$1" "$hub/hub/v1/simulator/scripts" | grep -q 204 || fail "script refused"; }
status() { call "$hub/hub/v1/payment-orders/$1" | jq -r '"\(.hubStatus) final=\(.final)"'; }

# 2. Settles: ACTC, then ACCP, ACSP and ACSC as events on payment-hub-acl.events.v1.
e="E2EDEMO${run}A"; echo "Submitted $e: ack $(submit "$e" | jq -r .ackStatus)"; sleep 3; echo "OK: $e is $(status "$e")"

# 3. The hub rejects at submission with an ISO code.
e="E2EDEMO${run}B"; script "{\"endToEndId\":\"$e\",\"scenario\":\"REJECT_AT_SUBMIT\",\"isoReasonCode\":\"AM04\"}"
echo "OK: $e refused: $(submit "$e" | jq -r '"\(.code) \(.reasonCode) (\(.isoReasonCode))"')"

# 4. The settled status is never pushed; the status query still finds it.
e="E2EDEMO${run}C"; script "{\"endToEndId\":\"$e\",\"scenario\":\"LOST_STATUS\"}"
submit "$e" >/dev/null; sleep 3; echo "OK: $e lost its push, the query says $(status "$e")"

# 5. End of day: the hub stands in and holds the order PDNG until the window closes.
call -o /dev/null -d '{"state":"STAND_IN","serviceLevels":["INSTANT"],"durationSeconds":300,"pendingAs":"ACK"}' "$hub/hub/v1/simulator/windows"
e="E2EDEMO${run}D"; echo "Submitted $e in the window: ack $(submit "$e" | jq -r .ackStatus), $(status "$e")"
echo "    window closed, released $(call -X DELETE "$hub/hub/v1/simulator/windows" | jq -r .released)"; sleep 3
echo "OK: $e is $(status "$e")"

# 6. One set of books (#348, #373): a settled payment lowers the balance core-acl shows, and the return puts it back.
#    The demo compose turns the core link on for the simulated hub; without it the balance never moves.
avail() { call "$core/core/v1/accounts/100-200001-1" | jq -r .availableBalance.amountMinor; }
poll() { # expected balance -> waits up to 15 s for core-acl to show it
  for _ in $(seq 1 15); do [[ "$(avail)" == "$1" ]] && return 0; sleep 1; done; return 1
}
before="$(avail)"
e="E2EDEMO${run}E"; script "{\"endToEndId\":\"$e\",\"scenario\":\"RETURN_AFTER_SETTLEMENT\",\"isoReasonCode\":\"AC04\",\"delaySeconds\":6}"
submit "$e" >/dev/null
poll $((before - 12500)) || fail "core-acl still shows $(avail), expected $((before - 12500)) after the settled payment (is ACL_SIMULATOR_CORE_LINK_ENABLED on?)"
echo "OK: $e settled (ACSC): core-acl shows $((before - 12500)), SGD 125.00 lower than $before"
poll "$before" || fail "core-acl still shows $(avail), expected $before after the return"
echo "OK: $e returned: core-acl shows $before again"
