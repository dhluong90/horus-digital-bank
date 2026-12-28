#!/usr/bin/env bash
# Scaffold a hexagonal service (ADR-0002, D-024).
#   tools/new-service.sh <kind> <name> [--port N] [--ping-path /p] [--downstream <name>:<path> [--downstream-port N]]
# kinds: domain (services/), process (process/), bff (experience/), edge (platform/), adapter (adapters/).
# The service is created with a ping endpoint, an optional downstream adapter, ArchUnit and unit tests.
# After running it, add the module to the root pom.xml and the service to deploy/compose.yml.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
tpl="$root/tools/templates"

usage() { sed -n '2,6p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit "${1:-2}"; }
[[ $# -ge 2 ]] || usage
kind="$1"; name="$2"; shift 2
port=""; ds=""; dsport=8080; pingopt=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --port) port="$2"; shift 2 ;;
    --ping-path) pingopt="$2"; shift 2 ;;
    --downstream) ds="$2"; shift 2 ;;
    --downstream-port) dsport="$2"; shift 2 ;;
    *) usage ;;
  esac
done

[[ "$name" =~ ^[a-z][a-z0-9]*(-[a-z0-9]+)*$ ]] || { echo "name must be kebab-case: $name" >&2; exit 2; }
case "$kind" in
  domain)  dir="services";   ping="/api/v1/ping";        defport=8082; pom="pom-domain.xml";  store=jdbc ;;
  process) dir="process";    ping="/process/v1/ping";    defport=8081; pom="pom-process.xml"; store=jdbc ;;
  bff)     dir="experience"; ping="/v1/ping";            defport=8080; pom="pom-bff.xml";     store=redis ;;
  edge)    dir="platform";   ping="";                    defport=8080; pom="";                store=none ;;
  adapter) dir="adapters";   ping="/adapter/v1/ping";    defport=8090; pom="pom-adapter.xml"; store=none ;;
  *) echo "unknown kind: $kind (domain, process, bff, edge, adapter)" >&2; exit 2 ;;
esac
port="${port:-$defport}"
[[ -z "$pingopt" ]] || ping="$pingopt"
target="$root/$dir/$name"
[[ ! -e "$target" ]] || { echo "$dir/$name already exists" >&2; exit 1; }

flat="${name//-/}"
pkg="com.horus.bap.$flat"
class="$(awk -F- '{for(i=1;i<=NF;i++) printf toupper(substr($i,1,1)) substr($i,2)}' <<<"$name")"
schema="${name//-/_}"

dsname=""; dspath=""
if [[ -n "$ds" ]]; then
  dsname="${ds%%:*}"; dspath="${ds#*:}"
  [[ "$dsname" =~ ^[a-z][a-z0-9]*(-[a-z0-9]+)*$ && "$dspath" == /* ]] || { echo "--downstream expects <name>:</path>" >&2; exit 2; }
fi
dspkg="${dsname//-/}"
dsenv="$(tr 'a-z-' 'A-Z_' <<<"$dsname")_URL"
dsprop="${dsenv}:http://localhost:${dsport}"

relroot="$(python3 -c "import os,sys;print(os.path.relpath(sys.argv[1],sys.argv[2]))" "$root" "$target")"

subst() {
  sed -e "s#@PKG@#$pkg#g" -e "s#@NAME@#$name#g" -e "s#@CLASS@#$class#g" -e "s#@KIND@#$kind#g" \
      -e "s#@SCHEMA@#$schema#g" -e "s#@PORT@#$port#g" -e "s#@PINGPATH@#$ping#g" -e "s#@RELROOT@#$relroot#g" \
      -e "s#@DSNAME@#$dsname#g" -e "s#@DSPKG@#$dspkg#g" -e "s#@DSPATH@#$dspath#g" -e "s#@DSENV@#$dsenv#g" \
      -e "s#@DSPROP@#$dsprop#g"
}
render() { mkdir -p "$(dirname "$2")"; subst < "$1" > "$2"; }

pkgpath="${pkg//.//}"
main="$target/src/main/java/$pkgpath"
test="$target/src/test/java/$pkgpath"

if [[ "$kind" == edge ]]; then
  render "$tpl/edge/pom.xml" "$target/pom.xml"
  render "$tpl/edge/java/Application.java" "$main/${class}Application.java"
  for f in filter/EdgeHeadersFilter.java ratelimit/FixedWindowRateLimiter.java ratelimit/RateLimitFilter.java; do
    render "$tpl/edge/java/$f" "$main/$f"
  done
  for f in FixedWindowRateLimiterTest.java RateLimitFilterTest.java; do
    render "$tpl/edge/test/$f" "$test/ratelimit/$f"
  done
  render "$tpl/edge/application.yml" "$target/src/main/resources/application.yml"
  echo "created $dir/$name (kind edge, package $pkg, port $port)"
  echo "next: add <module>$dir/$name</module> to pom.xml and a service entry to deploy/compose.yml"
  exit 0
fi
render "$tpl/$pom" "$target/pom.xml"
(cd "$tpl/java" && find . -type f) | while read -r f; do
  f="${f#./}"
  if [[ "$f" == Application.java ]]; then render "$tpl/java/$f" "$main/${class}Application.java"
  else render "$tpl/java/$f" "$main/$f"; fi
done
[[ -z "$dsname" ]] || render "$tpl/downstream/HttpDownstreamPing.java" "$main/adapter/out/$dspkg/HttpDownstreamPing.java"
if [[ "$kind" == bff ]]; then render "$tpl/bff-java/config/SecurityConfig.java" "$main/config/SecurityConfig.java"; fi
render "$tpl/test/PingServiceTest.java" "$test/application/service/PingServiceTest.java"
render "$tpl/test/ArchitectureTest.java" "$test/ArchitectureTest.java"

res="$target/src/main/resources"
mkdir -p "$res"
{
  subst < "$tpl/resources/application-common.yml"
  echo "spring:"
  echo "  application:"
  echo "    name: $name"
  subst < "$tpl/resources/$store.yml"
  [[ "$kind" != process ]] || cat "$tpl/resources/engines.yml"
} > "$res/application.yml"
if [[ "$store" == jdbc ]]; then
  render "$tpl/resources/V1__baseline.sql" "$res/db/migration/V1__baseline.sql"
fi

echo "created $dir/$name (kind $kind, package $pkg, port $port)"
echo "next: add <module>$dir/$name</module> to pom.xml and a service entry to deploy/compose.yml"
