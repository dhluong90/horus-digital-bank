#!/usr/bin/env bash
# Fails when a service's application.yml points at localhost by default (${VAR:http://localhost:...}) and
# deploy/compose.yml does not set VAR for that service. Inside a container localhost is the container itself,
# so the call fails at run time while `docker compose config` still passes (D1 of #309: SCREENING_URL).
# A deliberate localhost default is listed in tools/compose-env-allow.txt as "<module-dir> <VAR>".
set -euo pipefail
cd "$(dirname "$0")/.."
docker compose -f deploy/compose.yml config --format json | python3 -c '
import json, re, sys, pathlib
cfg = json.load(sys.stdin)
allow = set()
p = pathlib.Path("tools/compose-env-allow.txt")
if p.exists():
    allow = {tuple(l.split()[:2]) for l in p.read_text().splitlines() if l.strip() and not l.startswith("#")}
pat = re.compile(r"\$\{([A-Z][A-Z0-9_]*):(?:[a-z]+://)?(?:localhost|127\.0\.0\.1)[^}]*\}")
bad = []
for name, svc in cfg["services"].items():
    mod = ((svc.get("build") or {}).get("args") or {}).get("MODULE_DIR")
    if not mod:
        continue
    env = svc.get("environment") or {}
    for f in pathlib.Path(mod, "src/main/resources").glob("application*.y*ml"):
        for var in sorted(set(pat.findall(f.read_text()))):
            if var not in env and (mod, var) not in allow:
                bad.append(f"{name}: {var} defaults to localhost in {f} but deploy/compose.yml does not set it")
for b in bad:
    print("FAIL", b)
if bad:
    sys.exit(1)
print("compose env check: OK")
'
