#!/usr/bin/env bash
# Install the HORUS Process Engine and Rule Engine into the local Maven repository.
# The engines (public project dhluong90/horus-Agentic-BPM) publish their jars and poms as GitHub release assets,
# not to a Maven registry, so a build needs them installed locally first. No credentials are needed.
# Idempotent: does nothing when the BOM is already installed.
set -euo pipefail

version="${BPM_VERSION:-1.0.0}"
repo="dhluong90/horus-Agentic-BPM"
m2="${M2_REPO:-$HOME/.m2/repository}"
base="$m2/io/github/dhluong90/bpm"

if [[ -f "$base/bpm-bom/$version/bpm-bom-$version.pom" && -f "$base/process-engine-spring-boot-starter/$version/process-engine-spring-boot-starter-$version.jar" ]]; then
  echo "engines $version already installed in $m2"
  exit 0
fi

work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT
api="https://api.github.com/repos/$repo/releases/tags/v$version"
auth=(); [[ -z "${GITHUB_TOKEN:-}" ]] || auth=(-H "Authorization: Bearer $GITHUB_TOKEN")
curl -fsSL ${auth[@]+"${auth[@]}"} "$api" | jq -r '.assets[].name | select(endswith(".jar") or endswith(".pom"))' > "$work/assets"

while read -r asset; do
  artifact="${asset%%-$version*}"
  dest="$base/$artifact/$version"
  mkdir -p "$dest"
  curl -fsSL -o "$dest/$asset" "https://github.com/$repo/releases/download/v$version/$asset"
done < "$work/assets"
echo "installed $(wc -l < "$work/assets" | tr -d ' ') engine files ($version) into $base"
