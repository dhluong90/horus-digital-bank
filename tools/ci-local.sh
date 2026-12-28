#!/usr/bin/env bash
# Run the checks of .github/workflows/ci.yml and contracts.yml on this machine.
# Usage: tools/ci-local.sh [base-ref]      (default base-ref: origin/main)
# Jobs, in order, fail fast: java, mock-core, compose, contracts.
# Not run here: the `web` job of ci.yml (type check, unit and browser tests of the web apps); it needs a browser and runs on GitHub.
# A tool that is not installed gives "SKIPPED: <tool> not installed", never a silent pass.
set -uo pipefail
cd "$(git rev-parse --show-toplevel)"
base="${1:-origin/main}"

export ASYNCAPI_METRICS=false

results=()
failed=0

# Docker pull hangs in the macOS credential helper: use an empty config that still sees the CLI plugins.
docker_cfg="$(mktemp -d)"; trap 'rm -rf "$docker_cfg"' EXIT
mkdir -p "$docker_cfg/cli-plugins"
[[ -d "$HOME/.docker/cli-plugins" ]] && ln -s "$HOME"/.docker/cli-plugins/* "$docker_cfg/cli-plugins/" 2>/dev/null
export DOCKER_CONFIG="$docker_cfg"

summary() {
  echo; echo "== CI summary"
  printf '  %s\n' "${results[@]}"
  [[ $failed -eq 0 ]] && echo "RESULT: PASS" || echo "RESULT: FAIL"
}

# job <name> <required tools, space separated> <function>
job() {
  local name="$1" tools="$2" fn="$3" t
  for t in $tools; do
    if ! command -v "$t" >/dev/null; then
      echo "== $name: SKIPPED: $t not installed"
      results+=("SKIPPED  $name ($t not installed)"); return 0
    fi
  done
  echo "== $name"
  local start=$SECONDS
  if "$fn"; then results+=("PASS     $name ($((SECONDS-start))s)")
  else results+=("FAIL     $name ($((SECONDS-start))s)"); failed=1; summary; exit 1; fi
}

# clean: contract tests are generated into target/, and a stale target/ skips new contracts.
# The full reactor builds libs/ itself, so no SNAPSHOT lib is read from ~/.m2.
j_java()      { tools/install-engines.sh && mvn -B -ntp clean verify; }
j_mock_core() { (cd libs/adapter-sdk/mock-servers/core && node --test); }
j_mock_notify() { (cd libs/adapter-sdk/mock-servers/notify && node --test); }
j_mock_screening() { (cd libs/adapter-sdk/mock-servers/screening && node --test); }
j_mock_fraud() { (cd libs/adapter-sdk/mock-servers/fraud && node --test); }
j_compose()   { tools/check-keycloak-descriptions.sh && docker compose -f deploy/compose.yml config -q && tools/check-compose-env.sh; }
j_contracts() { api/check-contracts.sh "$base"; }
j_profile()   { tools/apply-profile.sh --check profiles/bank-a/profile.yaml && tools/test-apply-profile-env.sh; }

job java           "java mvn curl jq" j_java
job mock-core      "node"             j_mock_core
job mock-notify    "node"             j_mock_notify
job mock-screening "node"             j_mock_screening
job mock-fraud     "node"             j_mock_fraud
job compose        "docker"           j_compose
job contracts      "node npx oasdiff git" j_contracts
job profile        "python3"          j_profile
summary
