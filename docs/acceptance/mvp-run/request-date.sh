#!/usr/bin/env bash
set -uo pipefail
source "${HORUS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)}/tools/demo-lib.sh"
signin
head="$work/head"
curl -sS -b "$jar" -D "$head" -o "$work/body" "$edge/v1/payments/requests/x"
code="$(awk 'NR==1{print $2}' "$head")"
stamp="$(awk 'tolower($1)=="date:"{sub(/^[^:]*: */,""); sub(/\r$/,""); print; exit}' "$head")"
expect "the answer comes" "$code" 200 "$(head -c 200 "$work/body")"
[[ -n "$stamp" ]] && ok "the answer has a Date header" "$stamp" || bad "the answer has no Date header" "$(tr -d '\r' <"$head" | head -12 | tr '\n' ' ')"
then_s="$(date -d "$stamp" +%s 2>/dev/null || date -j -u -f '%a, %d %b %Y %H:%M:%S GMT' "$stamp" +%s 2>/dev/null || echo 0)"
skew=$(( $(date +%s) - then_s )); (( skew < 0 )) && skew=$(( -skew ))
expect_re "its time is now" "$skew" '^([0-9]|[1-9][0-9]|1[01][0-9])$' "$skew s apart"
demo_finish
