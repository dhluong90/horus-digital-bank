#!/usr/bin/env bash
# The mark of the committed product: a hash of every top-level entry except demos/, so a fix to a scene does not make the other clips old.
set -euo pipefail
cd "$(dirname "$0")/../../.."
git ls-tree "${1:-HEAD}" | grep -v $'\tdemos$' | git hash-object --stdin | cut -c1-12
