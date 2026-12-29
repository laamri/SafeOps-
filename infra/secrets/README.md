# CLOUD-US4: initialize operator-owned secrets

Status: the user initialized application and SES on 14 December 2026. Read-only
metadata verification confirms one current version each; the four DB containers
remain empty. **Do not rerun initialization.** Follow the
[delivery and acceptance handoff](../../docs/cloud-us4-handoff.md) for the focused
scope, property inventory and pending evidence. Operational IDs, approval records,
plans and sensitive validation logs remain private, outside the publication candidate.

`initialize.py` uses Python 3.10+, Boto3 with CRT for `aws login` profiles, and PyYAML.
Install into a virtual environment, not the application's environment:

```powershell
python -m venv <private-venv-directory>
& <private-venv-directory>/Scripts/python.exe -m pip install -r infra/secrets/requirements.txt
```

The account, region, application KMS key and six exact container ARNs are pinned
to the validated Phase 1 deployment. The account id and the key id are not in Git:
the account comes from the ignored `infra/terraform/backend.hcl`, the key from
`alias/tiko-data`, and every container must use that key. A replacement resource requires code review;
the tool never creates containers or keys. It never reads `.env`, takes a value
argument, writes a value file, or uses Terraform/subprocesses to transport values.

The default command is an offline plan: no AWS calls and no random generation.

```powershell
python infra/secrets/initialize.py plan
```

`check --profile tiko` is metadata-only: account/key/rotation/container identity,
ownership tags and version counts; no GetSecretValue or PutSecretValue. It needs
the SDK dependencies and a valid profile. It does not approve initialization.
Add `--expect-empty` to stop on any existing version. Only the `tiko` profile using
the temporary `login` provider and an assumed-role identity is accepted; static
credentials and fallback providers are refused before service clients are built.

The following records the **historical initialization command already run by the user**;
it is not the next step or an invitation to write again:

```powershell
python infra/secrets/initialize.py initialize --profile tiko --confirm-initialization --quiet-window-confirmed --fresh-keycloak-confirmed
```

Its proposed defaults are new self-managed Keycloak, an in-cluster RabbitMQ user
`tiko`, fake payments and disabled SMTP. It writes at most the first version of
`tiko/production/application` and `tiko/production/ses`. The four DB containers
are exclusively initialized by db-setup when RDS is separately approved.
It will not make the current production ConfigMap compatible automatically.

After separate mode approval, optional flags are `--payments stripe-test`,
`--mail ses`, and `--broker existing`. Supplied integration credentials are read
with hidden input and confirmation in an interactive terminal; echoed stdin
fallback is refused. There are no secret-value flags, environment-variable inputs,
plaintext input files or debug modes. The broker username remains `tiko` to match
the current manifests; other usernames require a reviewed manifest/helper change.

Initialization requires a quiet window for **all secret writers**, including
operator tools, db-setup and rotation, not just Terraform. Each container is
checked again before writing. A deterministic per-ARN UUID token protects concurrent
copies/retries of this first-initialization tool from replacing a version with
different data. AWS PutSecretValue does not provide a general atomic "only if
empty" condition; the quiet window is still required against other writers.
The two container writes are not a transaction. A partial/ambiguous outcome stops;
rerunning validates/retains the existing value and creates only a missing version.
No overwrite/rotation/missing-property repair is performed automatically.

Existing values must have the expected complete schema and selected integration
mode. A mismatch stops for review. No raw SDK exception, JSON input, value or value
hash is rendered. First application initialization requires the fresh-Keycloak
confirmation; a normal retaining rerun does not need that additional flag.
This tool does not import credentials from an existing external identity system.

## Local verification

Build the local test dependency image (no AWS access), then run:

```powershell
docker build --tag tiko-cloud-us4-db-fixture:local infra/secrets/tests/fixtures
python -m unittest discover -s infra/secrets/tests -v
```

The DB fixture executes the real Bash/jq scripts in a read-only, nonroot container
with networking disabled and a private tmpfs; its fake `aws`/`psql` commands hold
only test credentials. Its writable tmpfs allows execution solely for those fake
commands. The real Job has installed binaries and private memory-backed handoff
files, and does not need executable files generated in `/work`.
The container is removed automatically; the small local test image remains reusable.
The suite skips its Docker fixture if that image is absent; a skipped fixture is
not evidence of password preservation. No test calls a real AWS client.

References: [AWS login provider / CRT](https://docs.aws.amazon.com/sdkref/latest/guide/feature-login-credentials.html),
[PutSecretValue idempotency](https://docs.aws.amazon.com/secretsmanager/latest/apireference/API_PutSecretValue.html).
