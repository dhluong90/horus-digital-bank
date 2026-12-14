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
echo "apply-profile env test passed: 24 h profile gives 24 h, SGD 350.50 gives 35050 minor, 6 h refused"
