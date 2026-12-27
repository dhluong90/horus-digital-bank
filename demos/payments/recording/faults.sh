#!/usr/bin/env bash
# The scenes in which the hub fails or sends money, one after another. Not `scene all`: with the bank's own settings a sixth payment
# to a new payee within 24 hours is held for a call, and that script makes seven.
set -euo pipefail
cd "$(dirname "$0")/../../.."
for scene in no-answer hub-reject return-after-settle inbound-credit; do tools/demo-payments.sh scene "$scene"; sleep 65; done
