# CLOUD-US4 — persistent secrets

Status: the approved persistent-only plan was applied to AWS on 14 December 2026:
one key, its alias and six empty containers. No secret initialization or EKS
deployment was performed in that persistent-only operation; no cluster
destruction/recreation proof yet. Operational evidence is retained privately.

Current follow-up: the user has initialized application/SES outside Terraform.
Use the [delivery and acceptance handoff](../../../docs/cloud-us4-handoff.md);
do not repeat initialization. Four DB containers remain empty for their setup Job.
Base: `feature1` at `2ed8780`. Related work: A3-8 / CYBER-598.

## Lifetime and ownership

| State | Resources | Session down |
| --- | --- | --- |
| `bootstrap/terraform.tfstate` | State bucket, its KMS key, budget, optional DNS, ECR and its KMS key | Kept, as before |
| **`secrets/terraform.tfstate`** | Application/data KMS key, alias, six empty secret containers | **Kept** |
| `platform/terraform.tfstate` | EKS, nodes, ESO IAM role and Pod Identity association | Destroyed |
| `gitops/terraform.tfstate` | Argo CD and ESO Helm releases | Destroyed |
| `data/terraform.tfstate` | RDS, security group, setup-job IAM identity | Destroyed |
| `network/terraform.tfstate` | VPC, subnets, NAT | Destroyed |

The repository already has several Terraform roots. CLOUD-US4 separates their
lifetimes without combining their existing states. The persistent root has **no
dependency on EKS, RDS, a VPC or Kubernetes**. Temporary roots consume its metadata.
The same encrypted S3 backend can hold the separate state keys; it is not necessary
to create another state bucket.

```mermaid
flowchart LR
  P[Persistent secrets state] --> K[KMS key]
  P --> S[Secrets Manager containers]
  T[Temporary platform state] --> I[ESO Pod Identity role]
  G[Temporary gitops state] --> E[External Secrets Operator]
  I --> E
  S --> E
  E --> KS[Kubernetes Secret tiko-secrets]
  KS --> B[Nine backend services]
```

`prevent_destroy` protects the KMS key, alias and containers, and containers have
a 30-day recovery window. These are Terraform safeguards, not protection from an
AWS administrator deleting resources outside Terraform. KMS rotation is enabled.
The original `alias/tiko-data` is preserved to allow an existing key to move between
states without replacing it or re-encrypting historical secret versions.

No `aws_secretsmanager_secret_version`, random password or secret-value data source
is used here. Terraform knows names, ARNs and key IDs only. Never put values in
tfvars, import files, CLI arguments, plans or Git. Remote state remains private,
encrypted and access-controlled; do not commit state or local backups.

## Decision with axis 5

For the AWS implementation, use **Secrets Manager + KMS + External Secrets Operator**.
Sealed Secrets remains the independently validated local kind experiment from A3-8
on `axe5-sayf`; it is not a second writer of `tiko-secrets` on EKS. This records the
implementation decision for axis-5 review; no external team approval is claimed.
ESO is a reader only: six exact secret ARNs, `GetSecretValue`/`DescribeSecret`, and
`kms:Decrypt` restricted to this key, Secrets Manager and the allowed encryption
contexts. Its temporary role is bound to the controller's cluster, namespace and
service account. It has no permission to write/delete secrets or read the RDS master.

The store is restricted to namespace `tiko`. The separate Grafana/Falco/Wazuh
placeholder stores and credentials remain outside this application story; they
must not point to this store without their own scope/permission review.

References: [ESO AWS authentication](https://external-secrets.io/latest/provider/aws-access/),
[EKS Pod Identity trust conditions](https://docs.aws.amazon.com/eks/latest/userguide/pod-id-role.html),
[Terraform secret metadata](https://registry.terraform.io/providers/hashicorp/aws/latest/docs/resources/secretsmanager_secret).

CYBER-632 adds a seventh container, `tiko/observability/grafana-admin` (`observability.tf`, not applied yet). It is not
in `eso_secret_arns`, and `observability` has its own namespaced `SecretStore`: the store of `tiko` is unchanged.

## Before touching AWS

1. Accept the invitation to the existing Tiko project; do not create another account.
2. Sign in locally: `aws login --profile tiko --region eu-north-1` (AWS CLI 2.32+).
3. Check `aws sts get-caller-identity --profile tiko` against the team account ID.
4. Obtain/recreate `infra/terraform/backend.hcl` from the **existing** bootstrap
   output, not a new bootstrap deployment. Account/region must match the team.
5. Inspect existing states and AWS metadata. If any resources below already exist,
   follow the migration section before running any apply/down.

No AWS credentials should be shared in chat. Set `AWS_PROFILE=tiko` in the terminal
used by Terraform. With a Terraform/provider version that cannot use login sessions,
use AWS's documented `credential_process` bridge; never copy temporary keys into tfvars.
See [AWS CLI browser login](https://docs.aws.amazon.com/cli/latest/userguide/cli-configure-sign-in.html).

## Fresh persistent deployment

Run separately from session.sh, after checking that these names/key alias are absent:

```sh
export AWS_PROFILE=tiko
terraform -chdir=infra/terraform/secrets init -backend-config=../backend.hcl
terraform -chdir=infra/terraform/secrets plan -out=persistent.tfplan
# Review: one KMS key, its alias and six empty containers; no secret versions.
terraform -chdir=infra/terraform/secrets apply persistent.tfplan
```

KMS and secret containers remain billed when EKS is gone. They are deliberately
excluded from `session.sh down`; this is the exception to the earlier all-disposable
application environment. Do not use `terraform destroy` on this root for a session.

## Migration of existing resources (no resource deletion)

Freeze applies/down across the team. Inspect the old data state and AWS first.
The changes in `data/secrets-migration.tf` are a no-destroy ownership hand-off,
but data now reads the new state: **do not try to apply data before the new state exists**.
Use the state hand-off below if the old data state still owns the resources.

1. Initialize `data` and `secrets` with the same existing backend settings. Keep
   private backups of both states **outside Git**, with restricted permissions.
   Record the actual KMS key ID, alias and secret ARNs from state/AWS metadata.
2. Check the key is Enabled, not pending deletion. Check existing secrets are not
   scheduled for deletion. Previously force-deleted secrets cannot be recovered by
   this change; do not invent replacement values and call that a migration.
3. Preview the ownership removal:

   ```sh
   terraform -chdir=infra/terraform/data state rm -dry-run \
     aws_kms_key.data aws_kms_alias.data aws_secretsmanager_secret.database
   ```

4. Once the six addresses are confirmed (one key, one alias, four database secrets),
   run the same command without `-dry-run`. This removes ownership from the old state;
   it does **not** delete AWS resources. Do not resume any other Terraform operation yet.
5. Create a local, ignored `secrets/migration.import.tf` with import blocks using
   the recorded IDs. Example structure, repeated for all four database secrets:

   ```hcl
   import {
     to = aws_kms_key.secrets
     id = "<existing-key-UUID>"
   }
   import {
     to = aws_kms_alias.secrets
     id = "alias/tiko-data"
   }
   import {
     to = aws_secretsmanager_secret.database["platform"]
     id = "<existing-secret-ARN>"
   }
   ```

   Also import `application["application"]` / `application["ses"]` if those
   containers already exist. Never import a secret value/version.
6. Plan the persistent root, review and apply the saved plan. Existing key ID and
   secret ARNs must stay identical; expect imports, metadata/protection updates
   and only missing containers created. **Stop for any destroy/replacement**.
7. Confirm the persistent outputs and AWS metadata. The next data plan must reuse
   the exact same KMS ARN, without RDS replacement. Then apply the reviewed data
   plan. The removed blocks prevent accidental deletion through this configuration.
8. Keep state backups until verification is complete; remove the local import file
   when finished. Session up/down refuses old resource ownership or unreadable state
   before any apply/destroy/Kubernetes cleanup.

If yesterday's teardown already removed everything, use the fresh path. Do not
restore an old state snapshot over a changed account or recreate missing secrets
until the team has verified what actually remains.

## Populate values outside Terraform

The prepared operator helper and complete property/consumer inventory are in
[infra/secrets](../../secrets/README.md) and the
[secret contract and delivery handoff](../../../docs/cloud-us4-handoff.md#secret-contract).
The user already initialized application/SES outside Terraform; do not repeat it.
The four DB containers remain empty for the separately approved database setup.
Any future initialization or integration-value change needs its own review and
authorization. This root remains metadata-only.

Use AWS Secrets Manager's console or an approved local secure-input procedure.
Do not place secret JSON in the repository, shell history or command arguments.

| Container | JSON properties | Writer |
| --- | --- | --- |
| `tiko/db/platform`, `/queue`, `/appointments`, `/keycloak` | `engine`, `host`, `port`, `dbname`, `username`, `password` | Existing db-setup job |
| `tiko/production/application` | `TIKO_CONTEXT_KEY`, `KC_ADMIN`, `KC_ADMIN_PASSWORD`, `PROVIDER_CLIENT_SECRET`, `PLATFORM_CLIENT_SECRET`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD`, `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET` | Authorized operator |
| `tiko/production/ses` | `TIKO_SMTP_USER`, `TIKO_SMTP_PASSWORD` | Authorized operator |

Generate `TIKO_CONTEXT_KEY` once with at least 32 random characters and retain it
across sessions. Generate the admin/client/broker passwords separately. Stripe may
use empty strings in both properties for fake payments; SMTP fields can be empty
only when the application is configured for simulated/local mail. Missing JSON
properties block synchronization; ESO must not silently substitute new values.

On a recreated RDS instance, db-setup keeps existing passwords and refreshes host/port.
Only database credentials persist: **database contents do not survive the existing
session teardown**. RDS's AWS-managed master secret belongs to the disposable RDS
instance, not the persistent application secret set, and ESO cannot read it.

## Full application session path (separately scoped)

The minimal CLOUD-US4 proof uses only EKS, ESO and the dedicated validation pod;
it does not require RDS or the complete application. Follow the handoff above.
The following describes the existing full session architecture for later use.

1. With the persistent state provisioned/migrated, populate the application/SMTP
   containers, review the temporary plans, then run the normal session up procedure.
   Platform creates the ESO identity; gitops installs ESO chart `2.15.0`; session.sh
   applies the ClusterSecretStore after CRDs exist and waits for Ready. The setup
   job creates/recreates the databases. Apply the production app overlay only after
   substituting its existing domain/RDS/MQ/image placeholders.
2. Check the store and `ExternalSecret/tiko-secrets` are Ready. No plaintext Secret
   manifest is applied. An empty remote container initially causes synchronization
   to fail, as expected; it succeeds once all required properties exist.
3. Check all nine backend deployments receive `TIKO_CONTEXT_KEY` via the same
   Secret/key. Never inject it into frontend, Keycloak or infrastructure pods.
   Environment-variable consumers require a controlled rollout after a real rotation;
   ESO updating a Secret alone does not restart already-running processes.
4. Before down, privately record the KMS key ID, secret ARNs and current version IDs
   using `describe-key` / `describe-secret` (metadata only). Record neither values
   nor hashes of passwords. Stop writes/rotation during this test.
5. Run a reviewed session down. Verify EKS and the ESO role are gone, but the same
   Enabled KMS key and six secret ARNs/versions remain. No cluster is needed for
   this AWS metadata check.
6. Recreate the temporary environment. ESO must recreate the Kubernetes Secret and
   backends must become Ready. Compare `TIKO_CONTEXT_KEY` and database passwords
   with the prior AWS versions **in memory**, without printing them. DB host/port
   and therefore database JSON version IDs can legitimately change.
7. Test ESO cannot read an unrelated secret or use another key, and capture only
   redacted statuses/metadata. This live IAM and teardown/recreation proof is still
   pending; mocked Terraform tests do not establish AWS acceptance.

## Local checks (no AWS or Kubernetes mutations)

```sh
terraform -chdir=infra/terraform/secrets init -backend=false
terraform -chdir=infra/terraform/secrets validate
terraform -chdir=infra/terraform/secrets test
# Repeat validate/test in data, platform and gitops after backend-disabled init.
python -m unittest discover -s infra/terraform/tests -p test_secrets_contract.py -v
```

The Python suite needs PyYAML, kubectl and Bash; session operations run against
stubs in an isolated temporary directory. It checks teardown boundaries, refusal
of unmigrated/unreadable states, the actual Kustomize output and complete secret-key
mapping. None of these commands applies to a real account or cluster.
