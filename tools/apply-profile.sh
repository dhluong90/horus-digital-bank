#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
default_profile="${repo_root}/profiles/bank-a/profile.yaml"

usage() {
  cat >&2 <<'EOF'
Usage: tools/apply-profile.sh --check [<profile.yaml>]

Validates a bank profile bundle before applying it.
Defaults to profiles/bank-a/profile.yaml when <profile.yaml> is omitted.
EOF
}

mode=""
profile_path=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --check)
      mode="check"
      shift
      if [[ $# -gt 0 && "$1" != -* ]]; then
        profile_path="$1"
        shift
      fi
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage
      exit 2
      ;;
  esac
done

if [[ "$mode" != "check" ]]; then
  usage
  exit 2
fi

if [[ -z "$profile_path" ]]; then
  profile_path="$default_profile"
fi

if [[ ! -f "$profile_path" ]]; then
  echo "ERROR: profile file not found: $profile_path" >&2
  exit 1
fi

if ! command -v python3 >/dev/null 2>&1; then
  echo "ERROR: python3 is required to validate profiles" >&2
  exit 1
fi

python3 - "$profile_path" <<'PY'
import re
import sys

MANDATORY_STAGES = (
    "pay-funds-reservation-v1",
    "pay-route-and-execute-v1",
    "pay-posting-v1",
)

# D-079: the profile chooses the backend of each anti-corruption layer. Add a backend here when its code ships.
REQUIRED_ACLS = ("core", "paymentHub")
KNOWN_ACL_BACKENDS = ("simulated",)

profile_path = sys.argv[1]
with open(profile_path, "r", encoding="utf-8") as fh:
    raw_lines = fh.readlines()


def strip_comment(line: str) -> str:
    in_single = False
    in_double = False
    for idx, ch in enumerate(line):
        if ch == "'" and not in_double:
            in_single = not in_single
        elif ch == '"' and not in_single:
            in_double = not in_double
        elif ch == "#" and not in_single and not in_double:
            return line[:idx]
    return line


def is_false_literal(val: str) -> bool:
    cleaned = val.strip().strip('"').strip("'").lower()
    return cleaned in {"false", "no", "off"}


def is_true_literal(val: str) -> bool:
    cleaned = val.strip().strip('"').strip("'").lower()
    return cleaned in {"true", "yes", "on"}


lines = []
for lineno, raw in enumerate(raw_lines, start=1):
    cleaned = strip_comment(raw).rstrip()
    if cleaned.strip():
        indent = len(cleaned) - len(cleaned.lstrip(" "))
        lines.append((lineno, indent, cleaned.strip()))

profile_name = ""
is_test_profile = False
violations = []

section = None
section_indent = -1
current_stage = None
current_stage_indent = -1
current_payment_type = None
current_payment_type_indent = -1
in_disabled_list = False
disabled_list_indent = -1
acl_backends = {}
current_acl = None
current_acl_indent = -1

for lineno, indent, content in lines:
    # Detect top-level metadata and sections
    if indent == 0:
        in_disabled_list = False
        current_stage = None
        current_payment_type = None
        current_acl = None
        if ":" in content:
            key, rest = [p.strip() for p in content.split(":", 1)]
            if key == "profile":
                profile_name = rest.strip('"').strip("'")
                if profile_name == "test" or profile_name.endswith("-test"):
                    is_test_profile = True
            elif key in {"test", "testProfile"} and is_true_literal(rest):
                is_test_profile = True
            elif key == "environment" and rest.strip('"').strip("'").lower() == "test":
                is_test_profile = True

            if key in {"stages", "paymentTypes"} and rest == "":
                section = key
                section_indent = indent
            else:
                section = key if rest == "" else None
                section_indent = indent
        continue

    if section == "stages":
        if indent <= section_indent:
            section = None
            current_stage = None
        else:
            if current_stage is None or indent <= current_stage_indent:
                if ":" in content and not content.startswith("-"):
                    stage_name, rest = [p.strip() for p in content.split(":", 1)]
                    current_stage = stage_name
                    current_stage_indent = indent
                    if rest.startswith("{"):
                        m = re.search(r"\benabled\s*:\s*([^,}]+)", rest)
                        if m and is_false_literal(m.group(1)):
                            if stage_name in MANDATORY_STAGES:
                                violations.append(
                                    f"line {lineno}: mandatory stage '{stage_name}' has enabled: false"
                                )
            else:
                if ":" in content:
                    k, v = [p.strip() for p in content.split(":", 1)]
                    if k == "enabled" and is_false_literal(v) and current_stage in MANDATORY_STAGES:
                        violations.append(
                            f"line {lineno}: mandatory stage '{current_stage}' has enabled: false"
                        )
            continue

    if section == "paymentTypes":
        if indent <= section_indent:
            section = None
            current_payment_type = None
            in_disabled_list = False
        else:
            if in_disabled_list and indent > disabled_list_indent and content.startswith("-"):
                item = content[1:].strip().strip('"').strip("'")
                if item in MANDATORY_STAGES:
                    violations.append(
                        f"line {lineno}: mandatory stage '{item}' listed in disabledStages under paymentType '{current_payment_type}'"
                    )
                continue
            elif in_disabled_list and indent <= disabled_list_indent:
                in_disabled_list = False

            if current_payment_type is None or indent <= current_payment_type_indent:
                if ":" in content and not content.startswith("-"):
                    pt_name, rest = [p.strip() for p in content.split(":", 1)]
                    current_payment_type = pt_name
                    current_payment_type_indent = indent
                    m = re.search(r"\bdisabledStages\s*:\s*\[([^\]]*)\]", rest)
                    if m:
                        items = [x.strip().strip('"').strip("'") for x in m.group(1).split(",") if x.strip()]
                        for item in items:
                            if item in MANDATORY_STAGES:
                                violations.append(
                                    f"line {lineno}: mandatory stage '{item}' listed in disabledStages under paymentType '{pt_name}'"
                                )
            else:
                if ":" in content and not content.startswith("-"):
                    k, v = [p.strip() for p in content.split(":", 1)]
                    if k == "disabledStages":
                        if v.startswith("["):
                            m = re.search(r"^\[([^\]]*)\]", v)
                            if m:
                                items = [x.strip().strip('"').strip("'") for x in m.group(1).split(",") if x.strip()]
                                for item in items:
                                    if item in MANDATORY_STAGES:
                                        violations.append(
                                            f"line {lineno}: mandatory stage '{item}' listed in disabledStages under paymentType '{current_payment_type}'"
                                        )
                        elif v == "":
                            in_disabled_list = True
                            disabled_list_indent = indent
            continue

    if section == "acl":
        if ":" in content and not content.startswith("-"):
            k, rest = [p.strip() for p in content.split(":", 1)]
            if current_acl is None or indent <= current_acl_indent:
                current_acl = k
                current_acl_indent = indent
                m = re.search(r"\bbackend\s*:\s*([^,}]+)", rest)
                acl_backends[k] = (lineno, m.group(1).strip().strip('"').strip("'") if m else None)
            elif k == "backend":
                acl_backends[current_acl] = (lineno, rest.strip('"').strip("'"))
        continue

    # Catch inline disabledStages anywhere else as a safety net
    m = re.search(r"\bdisabledStages\s*:\s*\[([^\]]*)\]", content)
    if m:
        items = [x.strip().strip('"').strip("'") for x in m.group(1).split(",") if x.strip()]
        for item in items:
            if item in MANDATORY_STAGES:
                violations.append(f"line {lineno}: mandatory stage '{item}' listed in disabledStages")

acl_violations = []
for name in REQUIRED_ACLS:
    line, backend = acl_backends.get(name, (None, None))
    if not backend:
        acl_violations.append(f"acl.{name}.backend is missing (D-079)")
    elif backend not in KNOWN_ACL_BACKENDS:
        acl_violations.append(
            f"line {line}: acl.{name}.backend '{backend}' is not a known backend ({', '.join(KNOWN_ACL_BACKENDS)})"
        )

failed = False
if not is_test_profile and violations:
    print(f"ERROR: Profile '{profile_path}' failed mandatory money-safety stage validation:", file=sys.stderr)
    for v in violations:
        print(f"  - {v}", file=sys.stderr)
    failed = True
if acl_violations:
    print(f"ERROR: Profile '{profile_path}' failed anti-corruption layer backend validation:", file=sys.stderr)
    for v in acl_violations:
        print(f"  - {v}", file=sys.stderr)
    failed = True
if failed:
    sys.exit(1)

print(f"Profile check passed: {profile_path} (profile={profile_name or 'unknown'}, test={is_test_profile})")
PY
