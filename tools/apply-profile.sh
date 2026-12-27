#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
default_profile="${repo_root}/profiles/bank-a/profile.yaml"

usage() {
  cat >&2 <<'EOF'
Usage: tools/apply-profile.sh --check [<profile.yaml>]
       tools/apply-profile.sh --emit-env [<profile.yaml>]
       tools/apply-profile.sh --emit-audit [<profile.yaml>]

--check     validates a bank profile bundle before applying it.
--emit-env  validates, then prints the service environment the profile drives, one NAME=value per line
            (NEW_DEVICE_COOLING_OFF_ENABLED, NEW_DEVICE_COOLING_OFF_HOURS, NEW_DEVICE_MAX_TOTAL_MINOR, and the SCAM_* values of #304, for
            payment-process; HELD_PAYMENT_EXPIRY_HOURS of #674, for payments; STEP_UP_AFTER_RELEASE_TIMEOUT and
            STEP_UP_NOT_CONFIRMED_LISTED_FOR of #716, for payment-process; PAYMENTS_ON_US_BANK_CODES of #744, for both). Append it to the environment file or pass it to
            the containers.
--emit-audit validates, then prints one JSON line, the audit event profile.applied.v1 (profile, version, SHA-256 of the file, payment
            types and who ran it, UTC time). The deployment pipeline stores it with the release record; a change of a payment type
            is therefore always an event with the digest of the profile that was applied (#340).
Defaults to profiles/bank-a/profile.yaml when <profile.yaml> is omitted.
EOF
}

mode=""
profile_path=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --check|--emit-env|--emit-audit)
      mode="${1#--}"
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

if [[ "$mode" != "check" && "$mode" != "emit-env" && "$mode" != "emit-audit" ]]; then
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

PAY_LIMITS_FILE="${PAY_LIMITS_FILE:-${repo_root}/process/payment-process/src/main/resources/rules/pay-limits.yaml}" \
python3 - "$profile_path" "$mode" <<'PY'
import re
import sys

# ADR-0008 and ADR-0009: the earmark stage (limit counter, optional channel hold) and the single hub hand-off.
MANDATORY_STAGES = (
    "pay-funds-reservation-v1",
    "pay-hub-submit-v1",
)

# ADR-0009: creditor kinds of the Payment Order v2 contract, and the plug-in each kind needs.
CREDITOR_KINDS = ("ACCOUNT", "PROXY", "BILLER", "OVERSEAS")
KIND_NEEDS_PLUGIN = {
    "PROXY": ("PROXY_DIRECTORY", "QR_DECODER"),
    "BILLER": ("BILLER_DIRECTORY",),
    "OVERSEAS": ("FX_QUOTE_PROVIDER",),
}
# Keys removed by ADR-0008, D-080 and D-081. A profile that still carries them is stale.
STALE_TOP_LEVEL = {
    "rails": "replaced by serviceLevels (ADR-0008)",
    "ledger": "the ledger left the digital bank (D-080); use holds and closeOfBusiness",
}
STALE_FEATURES = {"standInCob": "stand-in belongs to the bank's hub or core (D-081)"}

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

# Second pass (ADR-0009): payment types against creditor kinds and plug-in methods, and stale keys.
def entries(section_name):
    """Children of a top-level section: name -> text of its line plus any deeper lines."""
    out, current, inside = {}, None, False
    for _, indent, content in lines:
        if indent == 0:
            inside = content.split(":", 1)[0].strip() == section_name
            current = None
            continue
        if not inside:
            continue
        if indent == 2 and ":" in content and not content.startswith("-"):
            current, rest = [x.strip() for x in content.split(":", 1)]
            out[current] = rest
        elif current is not None:
            out[current] += " " + content
    return out


def flow_list(text, key):
    m = re.search(r"\b" + key + r"\s*:\s*\[([^\]]*)\]", text)
    return [x.strip().strip('"').strip("'") for x in m.group(1).split(",") if x.strip()] if m else None


def flow_scalar(text, key):
    m = re.search(r"\b" + key + r"\s*:\s*([^,}\s]+)", text)
    return m.group(1).strip('"').strip("'") if m else None


config_violations = []
for lineno, indent, content in lines:
    if indent == 0 and ":" in content:
        key = content.split(":", 1)[0].strip()
        if key in STALE_TOP_LEVEL:
            config_violations.append(f"line {lineno}: '{key}' is stale: {STALE_TOP_LEVEL[key]}")
for name, text in entries("features").items():
    if name in STALE_FEATURES:
        config_violations.append(f"features.{name} is stale: {STALE_FEATURES[name]}")

methods = {name: flow_scalar(text, "plugin") for name, text in entries("methods").items()}
service_levels = set(entries("serviceLevels"))
for pt, text in entries("paymentTypes").items():
    if (flow_scalar(text, "direction") or "OUTBOUND") == "INBOUND":
        continue
    kinds = flow_list(text, "creditorKinds")
    if not kinds:
        config_violations.append(f"paymentTypes.{pt}: creditorKinds is missing (ADR-0009)")
        kinds = []
    for kind in kinds:
        if kind not in CREDITOR_KINDS:
            config_violations.append(f"paymentTypes.{pt}: creditor kind '{kind}' is not one of {', '.join(CREDITOR_KINDS)}")
    used = flow_list(text, "methods") or []
    for m in used:
        if m not in methods:
            config_violations.append(f"paymentTypes.{pt}: method '{m}' is not defined in methods")
    plugins = {methods.get(m) for m in used}
    for kind, needed in KIND_NEEDS_PLUGIN.items():
        if kind in kinds and not plugins.intersection(needed):
            config_violations.append(
                f"paymentTypes.{pt}: creditor kind {kind} needs a method with plugin {' or '.join(needed)}"
            )
    level = flow_scalar(text, "serviceLevel")
    if level is None:
        config_violations.append(f"paymentTypes.{pt}: serviceLevel is missing")
    elif level not in service_levels:
        config_violations.append(f"paymentTypes.{pt}: serviceLevel '{level}' is not defined in serviceLevels")

# Issue #290: a QR decoder's resolveWith maps the proxy type found in the payload to the method that resolves it. Each value must be
# a defined PROXY_DIRECTORY method whose proxyType equals the key; otherwise a typo passes the check and fails only at run time.
class Unparsed(ValueError):
    """A profile shape this checker does not read. It fails the check (fail closed) rather than being skipped."""


MAX_FLOW_DEPTH = 4
KEY_PATTERN = re.compile(r"^[A-Za-z][A-Za-z0-9_]*$")


def parse_flow(text, pos=0, depth=0):
    """Parse a YAML flow mapping or plain scalar starting at text[pos]; returns (value, next_pos). Raises Unparsed on anything else."""
    if depth > MAX_FLOW_DEPTH:
        raise Unparsed(f"flow mappings nested deeper than {MAX_FLOW_DEPTH}")
    while pos < len(text) and text[pos] == " ":
        pos += 1
    if pos < len(text) and text[pos] in "[&*!|>":
        raise Unparsed(f"unsupported YAML construct '{text[pos]}' (sequence, anchor, alias, tag or block scalar)")
    if pos < len(text) and text[pos] == "{":
        out, pos = {}, pos + 1
        while True:
            while pos < len(text) and text[pos] in " ,":
                pos += 1
            if pos >= len(text):
                raise Unparsed("flow mapping is not closed with '}'")
            if text[pos] == "}":
                return out, pos + 1
            colon = text.find(":", pos)
            if colon < 0:
                raise Unparsed("flow mapping entry without ':'")
            key = text[pos:colon].strip().strip('"').strip("'")
            if not KEY_PATTERN.match(key):
                raise Unparsed(f"key '{key}' is not a plain name")
            if key in out:
                raise Unparsed(f"duplicate key '{key}'")
            value, pos = parse_flow(text, colon + 1, depth + 1)
            out[key] = value
    end = pos
    while end < len(text) and text[end] not in ",}":
        end += 1
    value = text[pos:end].strip().strip('"').strip("'")
    if "{" in value or ":" in value:
        raise Unparsed(f"value '{value}' is not a plain scalar")
    return value, end


def block_section(section_name):
    """A top-level block mapping as nested dicts. A flow mapping on a line is parsed too, so both styles give the same result.
    Anything else in the section (lists, a flow mapping on the section line, anchors, a line without a key) raises Unparsed."""
    root, stack, inside = {}, [], False
    for lineno, indent, content in lines:
        if indent == 0:
            key, _, rest = content.partition(":")
            inside = key.strip() == section_name
            if inside and rest.strip():
                raise Unparsed(f"write {section_name} as one entry per line, not on the '{section_name}:' line (line {lineno})")
            stack = [(-1, root)] if inside else []
            continue
        if not inside:
            continue
        if content.startswith("-") or ":" not in content:
            raise Unparsed(f"line {lineno}: '{content}' is not a 'key: value' entry")
        key, rest = [x.strip() for x in content.split(":", 1)]
        if not KEY_PATTERN.match(key):
            raise Unparsed(f"line {lineno}: key '{key}' is not a plain name")
        while stack and stack[-1][0] >= indent:
            stack.pop()
        parent = stack[-1][1]
        if key in parent:
            raise Unparsed(f"line {lineno}: duplicate key '{key}'")
        if rest == "":
            parent[key] = {}
            stack.append((indent, parent[key]))
        else:
            try:
                parent[key] = parse_flow(rest)[0]
            except Unparsed as err:
                raise Unparsed(f"line {lineno}: {err}") from None
    return root


# YAML forbids tabs in indentation; this reader counts spaces, so a tab would move a line to another section unseen.
for lineno, raw in enumerate(raw_lines, start=1):
    if re.match(r"^ *\t", raw):
        config_violations.append(f"line {lineno}: PROFILE_UNPARSED tab in indentation")

try:
    method_defs = block_section("methods")
except Unparsed as err:
    config_violations.append(f"methods: PROFILE_UNPARSED {err}")
    method_defs = {}
for code, spec in method_defs.items():
    if not isinstance(spec, dict):
        config_violations.append(f"methods.{code}: PROFILE_UNPARSED a method must be a mapping")
        continue
    resolve_with = spec.get("resolveWith")
    if spec.get("plugin") != "QR_DECODER":
        if resolve_with is not None:
            config_violations.append(
                f"methods.{code}: RESOLVE_WITH_NOT_QR_DECODER resolveWith is only for a QR_DECODER method")
        continue
    if not isinstance(resolve_with, dict) or not resolve_with:
        config_violations.append(
            f"methods.{code}: RESOLVE_WITH_MISSING a QR_DECODER needs a resolveWith map from proxy type to method")
        continue
    for proxy_type, target in resolve_with.items():
        target_spec = method_defs.get(target)
        where = f"methods.{code}.resolveWith.{proxy_type}"
        if not re.match(r"^[A-Z][A-Z0-9_]{1,19}$", proxy_type):
            config_violations.append(f"{where}: RESOLVE_WITH_KEY_INVALID the key must be a proxy type such as MOBILE or UEN")
        elif not isinstance(target, str):
            config_violations.append(f"{where}: RESOLVE_WITH_METHOD_UNKNOWN the value must be a method code")
        elif not isinstance(target_spec, dict):
            config_violations.append(f"{where}: RESOLVE_WITH_METHOD_UNKNOWN '{target}' is not defined in methods")
        elif target_spec.get("plugin") != "PROXY_DIRECTORY":
            config_violations.append(
                f"{where}: RESOLVE_WITH_NOT_PROXY_DIRECTORY '{target}' has plugin {target_spec.get('plugin')}, not PROXY_DIRECTORY")
        elif target_spec.get("proxyType") != proxy_type:
            config_violations.append(
                f"{where}: RESOLVE_WITH_PROXY_TYPE_MISMATCH '{target}' resolves proxyType {target_spec.get('proxyType')}, not {proxy_type}")

# D-103, D-104 (#302): the new-device cooling-off. The one regulatory floor is the SRF minimum of 12 hours after a digital security
# token is activated; a bank may set it higher, never lower. The total is a money string with two decimals, never a float.
NEW_DEVICE_FLOOR_HOURS = 12
try:
    new_device = block_section("newDevice")
except Unparsed as err:
    config_violations.append(f"newDevice: PROFILE_UNPARSED {err}")
    new_device = {}
if new_device:
    hours = str(new_device.get("coolingOffHours", NEW_DEVICE_FLOOR_HOURS)).strip()
    if not re.fullmatch(r"[0-9]+", hours):
        config_violations.append("newDevice.coolingOffHours: COOLING_OFF_HOURS_INVALID must be a whole number of hours")
    elif int(hours) < NEW_DEVICE_FLOOR_HOURS:
        config_violations.append(
            f"newDevice.coolingOffHours: BELOW_REGULATORY_FLOOR {hours} is below the {NEW_DEVICE_FLOOR_HOURS} hour SRF minimum after a security token is activated")
    total = str(new_device.get("maxTotalSgd", "0.00")).strip().strip('"').strip("'")
    if not re.fullmatch(r"[0-9]+\.[0-9]{2}", total):
        config_violations.append("newDevice.maxTotalSgd: MAX_TOTAL_INVALID must be an amount with two decimals, for example 200.00")

# D-103, D-105 (#304): scam cut-offs and the call-back hold. Whole numbers; the cut-offs in order; the call hours in order; a real zone name.
try:
    scam = block_section("scam")
    scam_hold = block_section("scamHold")
except Unparsed as err:
    config_violations.append(f"scam: PROFILE_UNPARSED {err}")
    scam, scam_hold = {}, {}
SCAM_DEFAULTS = {"warnScore": 40, "holdScore": 70}
HOLD_DEFAULTS = {"callBackHours": 4, "expiryHours": 24, "callHoursStart": 8, "callHoursEnd": 21, "timezone": "Asia/Singapore"}
def scam_value(section, name, defaults):
    return str(section.get(name, defaults[name])).strip().strip('"').strip("'")
if scam or scam_hold:
    for name, low, high in (("warnScore", 0, 100), ("holdScore", 1, 100)):
        v = scam_value(scam, name, SCAM_DEFAULTS)
        if not re.fullmatch(r"[0-9]+", v) or not low <= int(v) <= high:
            config_violations.append(f"scam.{name}: SCORE_INVALID must be a whole number from {low} to {high}")
    for name in ("callBackHours", "expiryHours"):
        v = scam_value(scam_hold, name, HOLD_DEFAULTS)
        if not re.fullmatch(r"[0-9]+", v) or int(v) < 1:
            config_violations.append(f"scamHold.{name}: HOURS_INVALID must be a whole number of hours, at least 1")
    for name, high in (("callHoursStart", 23), ("callHoursEnd", 24)):
        v = scam_value(scam_hold, name, HOLD_DEFAULTS)
        if not re.fullmatch(r"[0-9]+", v) or int(v) > high:
            config_violations.append(f"scamHold.{name}: HOUR_INVALID must be a whole hour from 0 to {high}, for example 8")
    if not config_violations:
        if int(scam_value(scam, "warnScore", SCAM_DEFAULTS)) > int(scam_value(scam, "holdScore", SCAM_DEFAULTS)):
            config_violations.append("scam.warnScore: SCORES_OUT_OF_ORDER warnScore must not be above holdScore")
        if int(scam_value(scam_hold, "callHoursStart", HOLD_DEFAULTS)) >= int(scam_value(scam_hold, "callHoursEnd", HOLD_DEFAULTS)):
            config_violations.append("scamHold.callHoursEnd: CALL_HOURS_OUT_OF_ORDER callHoursEnd must be after callHoursStart")
        if int(scam_value(scam_hold, "expiryHours", HOLD_DEFAULTS)) < int(scam_value(scam_hold, "callBackHours", HOLD_DEFAULTS)):
            config_violations.append("scamHold.expiryHours: EXPIRY_BEFORE_CALL_BACK expiryHours must not be below callBackHours")
    zone = scam_value(scam_hold, "timezone", HOLD_DEFAULTS)
    try:
        import zoneinfo
        zoneinfo.ZoneInfo(zone)
    except Exception:
        config_violations.append(f"scamHold.timezone: TIMEZONE_UNKNOWN '{zone}' is not an IANA zone")

# #744: the bank's own codes, read by payments and payment-process; without them a bank could not tell its own accounts from another's.
own_match = re.search(r"^ownBankCodes:\s*\[([^\]]*)\]", "\n".join(strip_comment(line).rstrip() for line in raw_lines), re.M)
own_bank_codes = [c.strip().strip('"').strip("'") for c in own_match.group(1).split(",")] if own_match else []
if not own_bank_codes or not all(re.fullmatch(r"[A-Z0-9]{4,11}", c) for c in own_bank_codes):
    config_violations.append("ownBankCodes: OWN_BANK_CODES_INVALID must be a list such as [HORUSSGSG], each 4 to 11 capital letters or digits")

# D-146 (#674): how long a payment held for a check waits for a decision. The same bounds as payments.held-payment.expiry-hours.
try:
    held_payment = block_section("heldPayment")
except Unparsed as err:
    config_violations.append(f"heldPayment: PROFILE_UNPARSED {err}")
    held_payment = {}
held_hours = str(held_payment.get("expiryHours", 24)).strip().strip('"').strip("'")
if not re.fullmatch(r"[0-9]+", held_hours) or not 1 <= int(held_hours) <= 720:
    config_violations.append("heldPayment.expiryHours: HOURS_INVALID must be a whole number of hours from 1 to 720")

# D-155 (#716): how long a payment the bank let go on waits for its customer. The same bounds as payment-process.step-up.after-release.
try:
    released_payment = block_section("releasedPayment")
except Unparsed as err:
    config_violations.append(f"releasedPayment: PROFILE_UNPARSED {err}")
    released_payment = {}
released = {}
for name, default, low, high, code in (("confirmMinutes", 120, 5, 1440, "MINUTES_INVALID"), ("notConfirmedListedHours", 24, 1, 168, "HOURS_INVALID")):
    released[name] = str(released_payment.get(name, default)).strip().strip('"').strip("'")
    if not re.fullmatch(r"[0-9]+", released[name]) or not low <= int(released[name]) <= high:
        config_violations.append(f"releasedPayment.{name}: {code} must be a whole number from {low} to {high}")

# #340 (Kien): the daily limit of a payment type in the profile and the pay-limits row of the same type must be the same figure.
# The profile line documents it, the row is what the process applies; a row whose daily limit is an input (the overseas types) is skipped.
import os
from decimal import Decimal
limits_file = os.environ.get("PAY_LIMITS_FILE", "")
if limits_file and os.path.isfile(limits_file):
    rows, row = [], {}
    with open(limits_file, "r", encoding="utf-8") as lf:
        for raw in lf:
            if re.match(r"\s*- id:", raw):
                row = {}
                rows.append(row)
            m = re.match(r"\s*(limitType|dailyLimit):\s*\"(.*)\"\s*$", raw)
            if m and rows:
                rows[-1][m.group(1)] = m.group(2).strip("'")
    for type_name, text in entries("paymentTypes").items():
        m = re.search(r"daily:\s*\{[^}]*currency:\s*([A-Z]{3})[^}]*amountMinor:\s*([0-9]+)", text)
        if not m:
            continue
        for r in rows:
            literal = re.fullmatch(r"([0-9]+(?:\.[0-9]+)?) ([A-Z]{3})", r.get("dailyLimit", ""))
            if r.get("limitType") == type_name and literal:
                minor = int(Decimal(literal.group(1)) * 100)
                if literal.group(2) != m.group(1) or minor != int(m.group(2)):
                    config_violations.append(
                        f"paymentTypes.{type_name}.limits.daily: DAILY_LIMIT_DISAGREES profile says {m.group(2)} minor {m.group(1)}, "
                        f"pay-limits says {r['dailyLimit']}; change both together")

failed = False
if config_violations:
    print(f"ERROR: Profile '{profile_path}' failed payment type configuration validation (ADR-0009):", file=sys.stderr)
    for v in config_violations:
        print(f"  - {v}", file=sys.stderr)
    failed = True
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

if sys.argv[2] == "emit-env":
    # #744: one value for payments and payment-process.
    print(f"PAYMENTS_ON_US_BANK_CODES={','.join(own_bank_codes)}")
    # #302: the profile drives the runtime. Hours are whole; the total is a two-decimal string turned into minor units without floats.
    features_text = entries("features").get("coolingOff", "false").strip().lower()
    major, minor = (str(new_device.get("maxTotalSgd", "0.00")).strip().strip('"').strip("'")).split(".")
    print(f"NEW_DEVICE_COOLING_OFF_ENABLED={'true' if features_text == 'true' else 'false'}")
    print(f"NEW_DEVICE_COOLING_OFF_HOURS={int(str(new_device.get('coolingOffHours', NEW_DEVICE_FLOOR_HOURS)).strip())}")
    print(f"NEW_DEVICE_MAX_TOTAL_MINOR={int(major) * 100 + int(minor)}")
    # #304: the scam stage and the call-back hold. The runtime flag is features.scamSignals.
    scam_text = entries("features").get("scamSignals", "false").strip().lower()
    print(f"SCAM_ENABLED={'true' if scam_text == 'true' else 'false'}")
    print(f"SCAM_WARN_SCORE={int(scam_value(scam, 'warnScore', SCAM_DEFAULTS))}")
    print(f"SCAM_HOLD_SCORE={int(scam_value(scam, 'holdScore', SCAM_DEFAULTS))}")
    print(f"SCAM_CALL_BACK_HOURS={int(scam_value(scam_hold, 'callBackHours', HOLD_DEFAULTS))}")
    print(f"SCAM_EXPIRY_HOURS={int(scam_value(scam_hold, 'expiryHours', HOLD_DEFAULTS))}")
    print(f"SCAM_CALL_OPENS={int(scam_value(scam_hold, 'callHoursStart', HOLD_DEFAULTS)) % 24:02d}:00")
    closes = int(scam_value(scam_hold, 'callHoursEnd', HOLD_DEFAULTS))
    print(f"SCAM_CALL_CLOSES={'23:59' if closes == 24 else f'{closes:02d}:00'}")
    print(f"SCAM_CALL_ZONE={scam_value(scam_hold, 'timezone', HOLD_DEFAULTS)}")
    # #674: read by payments only; payment-process gets the end of each hold from the order.
    print(f"HELD_PAYMENT_EXPIRY_HOURS={int(held_hours)}")
    # #716: read by payment-process.
    print(f"STEP_UP_AFTER_RELEASE_TIMEOUT=PT{int(released['confirmMinutes'])}M")
    print(f"STEP_UP_NOT_CONFIRMED_LISTED_FOR=PT{int(released['notConfirmedListedHours'])}H")
elif sys.argv[2] == "emit-audit":
    import datetime
    import getpass
    import hashlib
    import json
    with open(profile_path, "rb") as fh:
        digest = hashlib.sha256(fh.read()).hexdigest()
    version = next((c.split(":", 1)[1].strip() for _, i, c in lines if i == 0 and c.startswith("version:")), None)
    print(json.dumps({
        "eventType": "profile.applied.v1",
        "occurredAt": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "profile": profile_name or "unknown",
        "version": int(version) if version and version.isdigit() else version,
        "sha256": digest,
        "paymentTypes": sorted(entries("paymentTypes")),
        "appliedBy": getpass.getuser(),
    }, separators=(",", ":")))
else:
    print(f"Profile check passed: {profile_path} (profile={profile_name or 'unknown'}, test={is_test_profile})")
PY
