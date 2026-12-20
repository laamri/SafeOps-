#!/usr/bin/env python3
"""CLOUD-US4 first initialization. Default: offline plan, no random values or AWS calls.

Only the two operator-owned containers can be written. Database values belong to
db-setup. Approval to run this program is separate from its explicit safety flags.
"""
import argparse
import getpass
import hmac
import json
import logging
import re
import secrets
import sys
import uuid
import warnings
from pathlib import Path

REGION = "eu-north-1"
APPLICATION = "tiko/production/application"
SMTP = "tiko/production/ses"
# Team rule: the account id and the KMS key id never live in Git. The account is read from the ignored
# infra/terraform/backend.hcl (bucket tiko-tfstate-<account>); the key is resolved from KEY_ALIAS by preflight.
BACKEND = Path(__file__).resolve().parents[2] / "infra/terraform/backend.hcl"
KEY_ALIAS = "alias/tiko-data"
# Suffixes AWS added to the six Phase 1 containers: the exact ARN still proves it is the same secret.
SECRET_SUFFIXES = {
    "tiko/db/platform": "CcjZad",
    "tiko/db/queue": "LgTHGh",
    "tiko/db/appointments": "CcjZad",
    "tiko/db/keycloak": "lpHJyk",
    APPLICATION: "YpNfsl",
    SMTP: "WgPUeg",
}
EXPECTED_ARNS = {}


def local_account(path=BACKEND):
    """Account named by the ignored backend.hcl, or "" when it is absent (offline plan, unit tests)."""
    try:
        text = path.read_text(encoding="utf-8")
    except OSError:
        return ""
    match = re.search(r'(?m)^\s*bucket\s*=\s*"tiko-tfstate-(\d{12})"', text)
    return match[1] if match else ""


def use_account(account):
    """Pins the account; the key stays unresolved until preflight reads KEY_ALIAS."""
    global ACCOUNT, ARN_PREFIX, KEY_ID, KEY_ARN
    ACCOUNT = account
    ARN_PREFIX = f"arn:aws:secretsmanager:{REGION}:{account}:secret:"
    KEY_ID = "unresolved"
    KEY_ARN = f"arn:aws:kms:{REGION}:{account}:key/{KEY_ID}"
    EXPECTED_ARNS.clear()  # updated in place: verify_eso.py imports this same dict
    EXPECTED_ARNS.update({name: f"{ARN_PREFIX}{name}-{suffix}" for name, suffix in SECRET_SUFFIXES.items()})


use_account(local_account())
APPLICATION_KEYS = {
    "TIKO_CONTEXT_KEY", "KC_ADMIN", "KC_ADMIN_PASSWORD", "PROVIDER_CLIENT_SECRET",
    "PLATFORM_CLIENT_SECRET", "RABBITMQ_USER", "RABBITMQ_PASSWORD",
    "STRIPE_SECRET_KEY", "STRIPE_WEBHOOK_SECRET",
}
SMTP_KEYS = {"TIKO_SMTP_USER", "TIKO_SMTP_PASSWORD"}
# RABBITMQ_USER is stored and checked (always "tiko") but not mapped: the in-cluster broker user is fixed in the manifests
MAPPED_APPLICATION_KEYS = APPLICATION_KEYS - {"RABBITMQ_USER"}
DB_PROPERTIES = {"engine", "host", "port", "dbname", "username", "password"}
ROOT = Path(__file__).resolve().parents[2]
MAPPING = ROOT / "infra/gitops/apps/tiko/overlays/prod/external-secret.yaml"


class InitializationError(Exception):
    """Only fixed, value-free messages may be passed to this exception."""


def require(condition, message):
    if not condition:
        raise InitializationError(message)


def mapping_contract(path=MAPPING):
    import yaml
    document = yaml.safe_load(path.read_text(encoding="utf-8"))
    grouped = {}
    targets = []
    for item in document["spec"]["data"]:
        remote = item["remoteRef"]
        target = item["secretKey"]
        database_targets = {"PLATFORM": "platform", "QUEUE": "queue", "APPOINTMENTS": "appointments", "KEYCLOAK": "keycloak"}
        expected = {key: (APPLICATION, key) for key in MAPPED_APPLICATION_KEYS}
        expected["DB_HOST"] = ("tiko/db/platform", "host")  # RDS address, the services build their JDBC URL from it
        expected.update({key: (SMTP, key) for key in SMTP_KEYS})
        for prefix, database in database_targets.items():
            expected[prefix + "_DB_USER"] = ("tiko/db/" + database, "username")
            expected[prefix + "_DB_PASSWORD"] = ("tiko/db/" + database, "password")
        require(expected.get(target) == (remote["key"], remote["property"]),
                "ExternalSecret property-to-target binding changed.")
        grouped.setdefault(remote["key"], set()).add(remote["property"])
        targets.append(item["secretKey"])
    require(len(targets) == len(set(targets)) == 19, "ExternalSecret target contract changed.")
    require(set(grouped) == set(EXPECTED_ARNS), "ExternalSecret container contract changed.")
    require(grouped[APPLICATION] == MAPPED_APPLICATION_KEYS and grouped[SMTP] == SMTP_KEYS,
            "Operator JSON property contract changed.")
    require(all(grouped[name] == {"username", "password"} | ({"host"} if name == "tiko/db/platform" else set())
                for name in grouped if "/db/" in name),
            "Database JSON property contract changed.")
    return grouped


def offline_plan(options):
    grouped = mapping_contract()
    return {
        "action": "plan-only", "awsCalls": 0, "valuesGenerated": 0,
        "account": ACCOUNT, "region": REGION, "profile": options.profile,
        "operatorContainers": {name: sorted(grouped[name]) for name in (APPLICATION, SMTP)},
        "databaseContainers": {name: "db-setup owns initialization; not written here"
                               for name in grouped if "/db/" in name},
        "payments": options.payments, "mail": options.mail, "broker": options.broker,
        "maximumFirstWrites": 2, "existingValues": "validate and retain; never overwrite",
        "deploymentBlockers": [
            "Use eks-demo for disabled integrations; resolve its RDS/image/domain placeholders before deployment.",
            "Integrate persistent ownership into develop before data/session operations.",
            "Approve temporary infrastructure and verify runtime TLS/logging before DB/bootstrap Jobs.",
        ],
    }


def hidden_input(name, optional=False):
    require(sys.stdin.isatty(), "Hidden input requires an interactive terminal; no stdin fallback.")
    with warnings.catch_warnings():
        warnings.simplefilter("error", getpass.GetPassWarning)
        value = getpass.getpass(f"{name} (hidden): ")
        require(optional or bool(value), "A required hidden input was empty.")
        require(not any(c.isspace() for c in value), "Hidden integration input contains whitespace.")
        if value:
            confirmation = getpass.getpass(f"Confirm {name} (hidden): ")
            require(hmac.compare_digest(value.encode(), confirmation.encode()), "Hidden inputs did not match.")
        return value


def new_payloads(options, read_hidden=hidden_input, only=(APPLICATION, SMTP)):
    # 32 random bytes = 256 bits; hex is accepted by Keycloak's bootstrap validator.
    result = {}
    if APPLICATION in only:
        application = {key: secrets.token_hex(32) for key in (
            "TIKO_CONTEXT_KEY", "KC_ADMIN_PASSWORD", "PROVIDER_CLIENT_SECRET",
            "PLATFORM_CLIENT_SECRET",
        )}
        application.update(KC_ADMIN="tiko-bootstrap", RABBITMQ_USER="tiko",
                           STRIPE_SECRET_KEY="", STRIPE_WEBHOOK_SECRET="")
        if options.broker == "existing":
            application["RABBITMQ_PASSWORD"] = read_hidden("Existing broker password for user tiko")
        else:
            application["RABBITMQ_PASSWORD"] = secrets.token_hex(32)
        if options.payments == "stripe-test":
            application["STRIPE_SECRET_KEY"] = read_hidden("STRIPE_SECRET_KEY (test mode)")
            application["STRIPE_WEBHOOK_SECRET"] = read_hidden("STRIPE_WEBHOOK_SECRET", optional=True)
        result[APPLICATION] = application
    if SMTP in only:
        result[SMTP] = dict.fromkeys(SMTP_KEYS, "")
        if options.mail == "ses":
            result[SMTP] = {key: read_hidden(key) for key in sorted(SMTP_KEYS)}
    return result


def validate_payload(name, payload, options):
    expected = APPLICATION_KEYS if name == APPLICATION else SMTP_KEYS
    require(isinstance(payload, dict) and set(payload) == expected,
            "Existing/generated JSON has missing or unexpected properties; review without overwriting.")
    require(all(isinstance(v, str) for v in payload.values()), "JSON properties must be strings.")
    if name == APPLICATION:
        for key in ("TIKO_CONTEXT_KEY", "KC_ADMIN_PASSWORD", "PROVIDER_CLIENT_SECRET", "PLATFORM_CLIENT_SECRET"):
            require(bool(re.fullmatch(r"[A-Za-z0-9_-]{32,}", payload[key])),
                    "A core value does not meet the required format; no automatic replacement.")
        require(bool(re.fullmatch(r"[A-Za-z0-9_.-]{1,64}", payload["KC_ADMIN"])),
                "Admin username has an unsupported format.")
        require(payload["RABBITMQ_USER"] == "tiko", "Broker user must match the current broker manifest.")
        require(bool(payload["RABBITMQ_PASSWORD"]) and not any(c.isspace() for c in payload["RABBITMQ_PASSWORD"]),
                "Broker password must be nonempty and contain no whitespace.")
        stripe, webhook = payload["STRIPE_SECRET_KEY"], payload["STRIPE_WEBHOOK_SECRET"]
        if options.payments == "disabled":
            require(stripe == webhook == "", "Existing payment mode differs; no overwrite performed.")
        else:
            require(bool(re.fullmatch(r"(?:sk|rk)_test_[A-Za-z0-9]{8,}", stripe)),
                    "Only Stripe TEST keys accepted by the application may be supplied.")
            require(not webhook or bool(re.fullmatch(r"whsec_[A-Za-z0-9]{8,}", webhook)),
                    "Stripe webhook signing secret format is invalid.")
    elif options.mail == "disabled":
        require(all(v == "" for v in payload.values()), "Existing mail mode differs; no overwrite performed.")
    else:
        require(all(v and not any(c.isspace() for c in v) for v in payload.values()),
                "SES mode requires both SMTP credentials without whitespace.")


def unique_json(text):
    def pairs(items):
        obj = {}
        for key, value in items:
            require(key not in obj, "Duplicate JSON property; review existing value without overwriting.")
            obj[key] = value
        return obj
    return json.loads(text, object_pairs_hook=pairs)


def clients(profile):
    # No SDK debug/wire logging, even if the importing process configured handlers.
    logging.disable(logging.CRITICAL)
    import boto3
    from botocore.config import Config
    require(profile == "tiko", "Only the reviewed tiko profile is accepted.")
    session = boto3.Session(profile_name=profile, region_name=REGION)
    credentials = session.get_credentials()
    require(credentials is not None and credentials.method == "login",
            "The tiko profile must use temporary aws login credentials; static/fallback credentials refused.")
    config = Config(connect_timeout=10, read_timeout=20,
                    retries={"mode": "standard", "total_max_attempts": 3},
                    ignore_configured_endpoint_urls=True)
    def client(service):
        return session.client(service, region_name=REGION, config=config,
                              endpoint_url=f"https://{service}.{REGION}.amazonaws.com")
    return client("sts"), client("kms"), client("secretsmanager")


def versions(sm, arn):
    result, token = [], None
    while True:
        page = sm.list_secret_version_ids(SecretId=arn, IncludeDeprecated=True,
                                         **({"NextToken": token} if token else {}))
        result.extend(page.get("Versions", []))
        token = page.get("NextToken")
        if not token:
            return tuple(sorted((v["VersionId"], tuple(sorted(v.get("VersionStages", [])))) for v in result))


def inspect_container(sm, name):
    arn = EXPECTED_ARNS[name]
    metadata = sm.describe_secret(SecretId=arn)
    require(metadata.get("ARN") == arn and metadata.get("Name") == name,
            "Container identity differs from the validated Phase 1 resource.")
    require(metadata.get("KmsKeyId") == KEY_ARN and not metadata.get("DeletedDate"),
            "Container encryption/deletion status differs from Phase 1.")
    tags = {t["Key"]: t["Value"] for t in metadata.get("Tags", [])}
    require(tags.get("project") == "tiko" and tags.get("lifecycle") == "persistent",
            "Persistent ownership tags are missing.")
    state = versions(sm, arn)
    stages = tuple(sorted((k, tuple(sorted(v))) for k, v in metadata.get("VersionIdsToStages", {}).items()))
    require(stages == tuple(v for v in state if v[1]),
            "Secret metadata changed during inspection; coordinate writers and retry.")
    return state


def preflight(sts, kms, sm):
    global KEY_ARN, KEY_ID
    require(bool(ACCOUNT), "infra/terraform/backend.hcl (ignored by Git) must name the tiko-tfstate-<account> bucket.")
    identity = sts.get_caller_identity()
    require(identity["Account"] == ACCOUNT, "Wrong AWS account; stopped.")
    require(identity.get("Arn", "").startswith(f"arn:aws:sts::{ACCOUNT}:assumed-role/"),
            "A temporary assumed-role session is required.")
    key = kms.describe_key(KeyId=KEY_ALIAS)["KeyMetadata"]
    require(str(key.get("Arn", "")).startswith(f"arn:aws:kms:{REGION}:{ACCOUNT}:key/")
            and key.get("KeyState") == "Enabled",
            "Unexpected or disabled persistent encryption key.")
    # Every container must then be encrypted with this exact key (inspect_container).
    KEY_ARN = key["Arn"]
    KEY_ID = KEY_ARN.rsplit("/", 1)[1]
    require(kms.get_key_rotation_status(KeyId=KEY_ARN).get("KeyRotationEnabled") is True,
            "Persistent key rotation must remain enabled.")
    return {name: inspect_container(sm, name) for name in sorted(EXPECTED_ARNS)}


def initialize(sts, kms, sm, options, read_hidden=hidden_input, emit=print):
    require(options.confirm_initialization and options.quiet_window_confirmed,
            "Initialization requires explicit write and secret-writer quiet-window confirmations.")
    mapping_contract()
    states = preflight(sts, kms, sm)
    payloads, missing = {}, []
    for name in (APPLICATION, SMTP):
        current = [version for version, stages in states[name] if "AWSCURRENT" in stages]
        require(not states[name] or len(current) == 1,
                "Existing versions have no unique AWSCURRENT; manual review required.")
        if current:
            response = sm.get_secret_value(SecretId=EXPECTED_ARNS[name], VersionId=current[0])
            require(response.get("VersionId") == current[0] and "SecretString" in response,
                    "Unexpected existing version or binary value.")
            payloads[name] = unique_json(response["SecretString"])
            validate_payload(name, payloads[name], options)
        else:
            missing.append(name)
    require(APPLICATION not in missing or options.fresh_keycloak_confirmed,
            "A first application seed requires fresh-Keycloak confirmation; existing identity import needs separate review.")
    if missing:
        # Build only missing payloads: never ask for replacement values on a rerun.
        proposed = new_payloads(options, read_hidden, only=missing)
        for name in missing:
            validate_payload(name, proposed[name], options)
            payloads[name] = proposed[name]
    # Every object/input is validated before the first write. The two writes are
    # not a transaction: a failed second write is safely resumable by a rerun.
    for name in (APPLICATION, SMTP):
        require(inspect_container(sm, name) == states[name],
                "Another writer changed a container; stopped without overwriting it.")
        if name not in missing:
            emit(json.dumps({"container": name, "status": "retained", "versionId": next(
                version for version, stages in states[name] if "AWSCURRENT" in stages)}))
            continue
        arn = EXPECTED_ARNS[name]
        # Stable per-container first-initialization token, never derived from a
        # value. Concurrent copies of this tool cannot replace that same version.
        token = str(uuid.uuid5(uuid.NAMESPACE_URL, arn + "/cloud-us4-initial-v1"))
        response = sm.put_secret_value(SecretId=arn, ClientRequestToken=token,
                                       SecretString=json.dumps(payloads[name], separators=(",", ":")))
        require(response.get("VersionId") == token, "Write outcome unexpected; inspect metadata before retrying.")
        require(inspect_container(sm, name) == ((token, ("AWSCURRENT",)),),
                "Post-write version state unexpected; stop all writers and inspect metadata.")
        # Read-back is in memory; no value or value hash is emitted.
        stored = sm.get_secret_value(SecretId=arn, VersionId=token)
        expected = json.dumps(payloads[name], sort_keys=True, separators=(",", ":"))
        actual = json.dumps(unique_json(stored["SecretString"]), sort_keys=True, separators=(",", ":"))
        require(hmac.compare_digest(expected.encode(), actual.encode()), "Read-back verification failed.")
        emit(json.dumps({"container": name, "status": "initialized", "versionId": token}))


class QuietParser(argparse.ArgumentParser):
    def error(self, message):
        raise InitializationError("Invalid arguments. Use --help; never supply secret values as arguments.")


def main(argv=None):
    parser = QuietParser(description=__doc__)
    parser.add_argument("action", nargs="?", choices=("plan", "check", "initialize"), default="plan")
    parser.add_argument("--profile", default="tiko")
    parser.add_argument("--payments", choices=("disabled", "stripe-test"), default="disabled")
    parser.add_argument("--mail", choices=("disabled", "ses"), default="disabled")
    parser.add_argument("--broker", choices=("in-cluster", "existing"), default="in-cluster")
    parser.add_argument("--confirm-initialization", action="store_true")
    parser.add_argument("--quiet-window-confirmed", action="store_true")
    parser.add_argument("--fresh-keycloak-confirmed", action="store_true")
    parser.add_argument("--expect-empty", action="store_true", help="Check mode: refuse any existing secret version")
    options = parser.parse_args(argv)
    mapping_contract()
    if options.action == "plan":
        print(json.dumps(offline_plan(options), indent=2))
        return 0
    if options.action == "initialize":
        require(options.confirm_initialization and options.quiet_window_confirmed,
                "Write mode is disabled without explicit write and secret-writer quiet-window confirmations.")
    sts, kms, sm = clients(options.profile)
    if options.action == "check":
        states = preflight(sts, kms, sm)
        require(not options.expect_empty or all(not state for state in states.values()),
                "Unexpected secret versions found; review metadata before initialization.")
        print(json.dumps({"action": "metadata-only", "account": ACCOUNT, "region": REGION,
                          "versionCounts": {name: len(state) for name, state in states.items()},
                          "authentication": "tiko temporary login / assumed role",
                          "secretValuesRead": False, "writes": 0}))
    else:
        initialize(sts, kms, sm, options)
    return 0


def entrypoint(argv=None):
    try:
        return main(argv)
    except InitializationError as error:
        print(str(error), file=sys.stderr)
    except (Exception, KeyboardInterrupt):
        # SDK/JSON/validation errors can contain request or response bodies.
        # Never render their repr/traceback. Earlier reported writes may exist.
        print("Stopped. No further writes attempted. Inspect metadata before retrying; raw errors suppressed.",
              file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(entrypoint())
