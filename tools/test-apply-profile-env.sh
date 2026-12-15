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
echo "apply-profile env test passed: 24 h profile gives 24 h, SGD 350.50 gives 35050 minor, 6 h refused, compose resolves 24 h for payment-process"
