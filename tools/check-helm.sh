#!/usr/bin/env bash
# Builds the dependency, lints and schema-checks every chart: the library chart, the namespace baseline and one chart per service.
# Needs helm and kubeconform. No cluster. Run from anywhere: tools/check-helm.sh
set -euo pipefail
cd "$(dirname "$0")/.."
command -v helm >/dev/null && command -v kubeconform >/dev/null || { echo "check-helm: install helm and kubeconform (brew install helm kubeconform)" >&2; exit 2; }
set_args=(--set image.repository=registry.example.com/horus/app --set image.tag=1.0.0)
helm lint deploy/helm/horus-service
helm lint deploy/helm/namespace-baseline
helm template baseline deploy/helm/namespace-baseline | kubeconform -strict -summary
for chart in $(find . -path ./node_modules -prune -o -path '*/deploy/helm/Chart.yaml' -print | sort); do
  dir=$(dirname "$chart")
  echo "== $dir"
  helm dependency build "$dir" >/dev/null
  name=$(grep '^name:' "$chart" | cut -d' ' -f2)
  kind_args=()
  [ -f "$dir/values-kind.yaml" ] && kind_args=(-f "$dir/values-kind.yaml")
  helm lint "$dir" "${set_args[@]}" ${kind_args[@]+"${kind_args[@]}"}
  helm template "$name" "$dir" "${set_args[@]}" ${kind_args[@]+"${kind_args[@]}"} | kubeconform -strict -summary
  if [ -f "$dir/values-kind.yaml" ]; then
    if helm template "$name" "$dir" "${set_args[@]}" >/dev/null 2>&1; then
      echo "check-helm: $dir rendered without plainAllowedSources; the guard must refuse" >&2; exit 1
    fi
    echo "negative test ok: $name refuses to render without values-kind.yaml"
  fi
done
