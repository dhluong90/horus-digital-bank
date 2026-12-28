#!/usr/bin/env bash
# #302: the profile drives the runtime. A profile with a 24 hour period and SGD 350.50 must give 24 hours and 35050 minor units
# in the service environment, and a period below the 12 hour floor must be refused.
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT

sed -e 's/coolingOffHours: 12 /coolingOffHours: 24 /' -e 's/maxTotalSgd: "200.00"/maxTotalSgd: "350.50"/' \
  "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/h24.yaml"
out="$("$repo_root/tools/apply-profile.sh" --emit-env "$tmp/h24.yaml")"
for expected in NEW_DEVICE_COOLING_OFF_ENABLED=true NEW_DEVICE_COOLING_OFF_HOURS=24 NEW_DEVICE_MAX_TOTAL_MINOR=35050; do
  grep -qx "$expected" <<<"$out" || { echo "FAIL: expected $expected in:" >&2; echo "$out" >&2; exit 1; }
done

sed -e 's/coolingOffHours: 12 /coolingOffHours: 6 /' "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/h6.yaml"
if "$repo_root/tools/apply-profile.sh" --emit-env "$tmp/h6.yaml" >/dev/null 2>"$tmp/err"; then
  echo "FAIL: a 6 hour period was accepted" >&2; exit 1
fi
grep -q BELOW_REGULATORY_FLOOR "$tmp/err" || { echo "FAIL: no BELOW_REGULATORY_FLOOR" >&2; exit 1; }
# #304: the scam cut-offs and the call-back hold reach the environment, and out-of-order cut-offs are refused.
sed -e 's/warnScore: 40 /warnScore: 50 /' -e 's/holdScore: 70 /holdScore: 85 /' -e 's/callBackHours: 4 /callBackHours: 6 /' \
  "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/scam.yaml"
out="$("$repo_root/tools/apply-profile.sh" --emit-env "$tmp/scam.yaml")"
for expected in SCAM_ENABLED=true SCAM_WARN_SCORE=50 SCAM_HOLD_SCORE=85 SCAM_CALL_BACK_HOURS=6 SCAM_EXPIRY_HOURS=24 SCAM_CALL_OPENS=08:00 SCAM_CALL_CLOSES=21:00 SCAM_CALL_ZONE=Asia/Singapore; do
  grep -qx "$expected" <<<"$out" || { echo "FAIL: expected $expected in:" >&2; echo "$out" >&2; exit 1; }
done
sed -e 's/warnScore: 40 /warnScore: 90 /' "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/order.yaml"
if "$repo_root/tools/apply-profile.sh" --emit-env "$tmp/order.yaml" >/dev/null 2>"$tmp/err"; then
  echo "FAIL: warnScore above holdScore was accepted" >&2; exit 1
fi
grep -q SCORES_OUT_OF_ORDER "$tmp/err" || { echo "FAIL: no SCORES_OUT_OF_ORDER" >&2; exit 1; }
# #674: the end of a hold for a check reaches the environment of payments, and a value out of bounds is refused.
sed -e '/^heldPayment:/,/expiryHours/s/expiryHours: 24 /expiryHours: 6 /' "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/held.yaml"
out="$("$repo_root/tools/apply-profile.sh" --emit-env "$tmp/held.yaml")"
grep -qx HELD_PAYMENT_EXPIRY_HOURS=6 <<<"$out" || { echo "FAIL: expected HELD_PAYMENT_EXPIRY_HOURS=6 in:" >&2; echo "$out" >&2; exit 1; }
if command -v docker >/dev/null 2>&1; then
  printf '%s\n' "$out" > "$tmp/held.env"
  got="$(docker compose --env-file "$tmp/held.env" -f "$repo_root/deploy/compose.yml" config --format json \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["services"]["payments"]["environment"]["HELD_PAYMENT_EXPIRY_HOURS"])')"
  [ "$got" = 6 ] || { echo "FAIL: compose payments has HELD_PAYMENT_EXPIRY_HOURS '$got'" >&2; exit 1; }
fi
for bad in 0 721; do
  sed -e "/^heldPayment:/,/expiryHours/s/expiryHours: 24 /expiryHours: $bad /" "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/heldbad.yaml"
  if "$repo_root/tools/apply-profile.sh" --emit-env "$tmp/heldbad.yaml" >/dev/null 2>"$tmp/err"; then
    echo "FAIL: heldPayment.expiryHours $bad was accepted" >&2; exit 1
  fi
  grep -q "heldPayment.expiryHours: HOURS_INVALID" "$tmp/err" || { echo "FAIL: no HOURS_INVALID for $bad" >&2; exit 1; }
done
# #716: the wait of a released payment and the time of the list reach the environment, and a value out of bounds is refused.
sed -e 's/confirmMinutes: 120 /confirmMinutes: 45 /' "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/released.yaml"
out="$("$repo_root/tools/apply-profile.sh" --emit-env "$tmp/released.yaml")"
for expected in STEP_UP_AFTER_RELEASE_TIMEOUT=PT45M STEP_UP_NOT_CONFIRMED_LISTED_FOR=PT24H; do
  grep -qx "$expected" <<<"$out" || { echo "FAIL: expected $expected in:" >&2; echo "$out" >&2; exit 1; }
done
for bad in 4 1441; do
  sed -e "s/confirmMinutes: 120 /confirmMinutes: $bad /" "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/releasedbad.yaml"
  if "$repo_root/tools/apply-profile.sh" --emit-env "$tmp/releasedbad.yaml" >/dev/null 2>"$tmp/err"; then
    echo "FAIL: releasedPayment.confirmMinutes $bad was accepted" >&2; exit 1
  fi
  grep -q "releasedPayment.confirmMinutes: MINUTES_INVALID" "$tmp/err" || { echo "FAIL: no MINUTES_INVALID for $bad" >&2; exit 1; }
done
# The values must reach the running service: the env file made from the 24 h profile, resolved by compose for payment-process.
if command -v docker >/dev/null 2>&1; then
  "$repo_root/tools/apply-profile.sh" --emit-env "$tmp/h24.yaml" > "$tmp/profile.env"
  resolved="$(docker compose --env-file "$tmp/profile.env" -f "$repo_root/deploy/compose.yml" config --format json \
    | python3 -c 'import json,sys; e=json.load(sys.stdin)["services"]["payment-process"]["environment"]; print("\n".join(f"{k}={e[k]}" for k in e if k.startswith("NEW_DEVICE")))')"
  for expected in NEW_DEVICE_COOLING_OFF_ENABLED=true NEW_DEVICE_COOLING_OFF_HOURS=24 NEW_DEVICE_MAX_TOTAL_MINOR=35050; do
    grep -qx "$expected" <<<"$resolved" || { echo "FAIL: compose payment-process lacks $expected, has:" >&2; echo "$resolved" >&2; exit 1; }
  done
  # With no env file the defaults hold: off, 12, 20000.
  d="$(docker compose --env-file /dev/null -f "$repo_root/deploy/compose.yml" config --format json \
    | python3 -c 'import json,sys; e=json.load(sys.stdin)["services"]["payment-process"]["environment"]; print(e["NEW_DEVICE_COOLING_OFF_ENABLED"],e["NEW_DEVICE_COOLING_OFF_HOURS"],e["NEW_DEVICE_MAX_TOTAL_MINOR"])')"
  [ "$d" = "false 12 20000" ] || { echo "FAIL: compose defaults are '$d'" >&2; exit 1; }
fi
# #744: the bank's own codes come from the profile and reach payments and payment-process as one value; a profile without them is refused.
sed -e 's/^ownBankCodes: \[HORUSSGSG\]/ownBankCodes: [BANKBSGX, BANKBSGY]/' "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/own.yaml"
"$repo_root/tools/apply-profile.sh" --emit-env "$tmp/own.yaml" > "$tmp/own.env"
grep -qx PAYMENTS_ON_US_BANK_CODES=BANKBSGX,BANKBSGY "$tmp/own.env" || { echo "FAIL: the bank's codes are not in the environment" >&2; exit 1; }
if command -v docker >/dev/null 2>&1; then
  got="$(docker compose --env-file "$tmp/own.env" -f "$repo_root/deploy/compose.yml" config --format json \
    | python3 -c 'import json,sys; s=json.load(sys.stdin)["services"]; print(*(s[n]["environment"]["PAYMENTS_ON_US_BANK_CODES"] for n in ("payments","payment-process")))')"
  [ "$got" = "BANKBSGX,BANKBSGY BANKBSGX,BANKBSGY" ] || { echo "FAIL: compose gives the bank codes '$got'" >&2; exit 1; }
fi
sed -e '/^ownBankCodes:/d' "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/noown.yaml"
if "$repo_root/tools/apply-profile.sh" --check "$tmp/noown.yaml" >/dev/null 2>"$tmp/err"; then
  echo "FAIL: a profile without the bank's codes was accepted" >&2; exit 1
fi
grep -q OWN_BANK_CODES_INVALID "$tmp/err" || { echo "FAIL: no OWN_BANK_CODES_INVALID" >&2; exit 1; }
# #340: a payment type added to the profile is validated and leaves one audit event with the digest of the applied file.
audit="$("$repo_root/tools/apply-profile.sh" --emit-audit "$repo_root/profiles/bank-a/profile.yaml")"
python3 - "$audit" "$(shasum -a 256 "$repo_root/profiles/bank-a/profile.yaml" | cut -d' ' -f1)" <<'PY' || { echo "FAIL: audit event is wrong: $audit" >&2; exit 1; }
import json, sys
e = json.loads(sys.argv[1])
assert e["eventType"] == "profile.applied.v1" and e["profile"] == "bank-a", e
assert e["sha256"] == sys.argv[2], e
assert "SG_FAMILY_ALLOWANCE" in e["paymentTypes"], e
PY
sed -e 's/creditorKinds: \[PROXY\], methods: \[PAYNOW_MOBILE\]/creditorKinds: [PROXY], methods: [NO_SUCH_METHOD]/' "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/badtype.yaml"
if "$repo_root/tools/apply-profile.sh" --emit-audit "$tmp/badtype.yaml" >/dev/null 2>"$tmp/err"; then
  echo "FAIL: a payment type with an undefined method was accepted" >&2; exit 1
fi
grep -q "NO_SUCH_METHOD" "$tmp/err" || { echo "FAIL: the refusal does not name the method" >&2; exit 1; }
# #340: the daily limit in the profile and the pay-limits row of the same type must agree; a profile that says S$2,500 against a S$2,000 row is refused.
sed -e 's/amountMinor: 200000 } } }   # #340/amountMinor: 250000 } } }   # #340/' "$repo_root/profiles/bank-a/profile.yaml" > "$tmp/baddaily.yaml"
grep -q 'amountMinor: 250000' "$tmp/baddaily.yaml" || { echo "FAIL: test setup did not change the daily limit" >&2; exit 1; }
if "$repo_root/tools/apply-profile.sh" --check "$tmp/baddaily.yaml" >/dev/null 2>"$tmp/err"; then
  echo "FAIL: a daily limit that disagrees with pay-limits was accepted" >&2; exit 1
fi
grep -q DAILY_LIMIT_DISAGREES "$tmp/err" || { echo "FAIL: no DAILY_LIMIT_DISAGREES" >&2; exit 1; }
"$repo_root/tools/apply-profile.sh" --check "$repo_root/profiles/bank-a/profile.yaml" >/dev/null || { echo "FAIL: the real profile no longer agrees with pay-limits" >&2; exit 1; }
echo "apply-profile env test passed: 24 h profile gives 24 h, SGD 350.50 gives 35050 minor, 6 h refused, compose resolves 24 h for payment-process"
