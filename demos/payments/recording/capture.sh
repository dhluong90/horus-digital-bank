#!/usr/bin/env bash
# Runs a check script and keeps its output for the check pages: capture.sh <log name> <command...>
# The log and its exit code go to raw/logs. The terminal shows the output too. The exit code is that of the script.
set -uo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
repo="$(cd "$here/../../.." && pwd)"
name="$1"; shift
mkdir -p "$here/raw/logs"
cd "$repo" || exit 1
"$@" 2>&1 | tee "$here/raw/logs/$name.log"
rc="${PIPESTATUS[0]}"
printf '{"source":"real","exit":%s,"build":"%s","at":"%s"}\n' "$rc" "$("$here/build-id.sh")" "$(date -u +%FT%TZ)" > "$here/raw/logs/$name.json"
exit "$rc"
