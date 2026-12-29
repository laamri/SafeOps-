# CLOUD-US4 team deployment guide

Use the shared TIKO account, Terraform roots and GitOps manifests. This guide is
for the team's next authorized deployment; it does not authorize deployment now.
No separate EKS environment is required for this story's delivery. The previously
approved network already exists; coordinate its reuse or separately approved
cleanup with the infrastructure owner. It includes a billed NAT/EIP.

## Reuse the persistent resources

Sign in with `aws login --profile tiko`, select `AWS_PROFILE=tiko` and region
`eu-north-1`, and verify `aws sts get-caller-identity --profile tiko` against the
team account. Reuse the existing ignored `infra/terraform/backend.hcl`; do not
create another backend or account. Initialize the existing secrets root:

```powershell
terraform '-chdir=infra/terraform/secrets' init '-backend-config=../backend.hcl' '-lockfile=readonly'
terraform '-chdir=infra/terraform/secrets' output -raw kms_key_arn
terraform '-chdir=infra/terraform/secrets' output -json database_secret_names
```

The remote key is `secrets/terraform.tfstate`. It already owns one rotating KMS
key, `alias/tiko-data` and six containers. Do not recreate/import/initialize them
just because a local `.terraform` directory is missing. Normal session teardown
never applies or destroys this root. If an older data state still owns these
resources, freeze deployment and follow the reviewed ownership hand-off in
[secrets/README](../infra/terraform/secrets/README.md); never delete/recreate them
to resolve ownership. Integrate all CLOUD-US4 ownership changes together.

## Initialize only missing values, outside Terraform

Application and SES already have their first versions. Leave them intact. Four
database containers remain empty until the normal database setup Job runs during
the team's authorized shared deployment. Install the SDK dependencies in a local
virtual environment using `infra/secrets/requirements.txt`. The following is a
metadata-only check, not a write:

```powershell
python infra/secrets/initialize.py check --profile tiko
```

For a genuinely missing application/SES version in this same reviewed account,
first run the offline `plan` command and review the modes. Only after authorizing
initialization and pausing all secret writers, the documented initializer supports:

```powershell
python infra/secrets/initialize.py initialize --profile tiko --payments disabled --mail disabled --broker in-cluster --confirm-initialization --quiet-window-confirmed --fresh-keycloak-confirmed
```

This is **not a command to rerun for today's already initialized containers**.
Existing valid values are retained; malformed/mode-incompatible values cause a
stop. The fresh-Keycloak confirmation must reflect reality. No `.env` copying,
plaintext input files, value arguments, debug logging or Terraform secret-version
resources are used. Optional integration provisioning is a separate story.

## Standard activation and dependency order

The supported normal entry point remains `bash infra/terraform/session.sh up`
(or `make -C infra/terraform up`), after team infrastructure authorization and
existing platform variables/images/endpoints are reviewed. It creates the normal
shared stack, including RDS; do not run it merely to perform CLOUD-US4 preparation.

The script now performs these steps without a separate manual ESO installation:

1. Check source/state ownership and existing persistent outputs; require one
   current application/SES version before any infrastructure apply.
2. Apply network, then platform. Platform includes ESO's scoped Pod Identity role,
   IAM read/decrypt policy, association and the Pod Identity agent.
3. Reject a SealedSecret or another/unmanaged Secret owner of `tiko-secrets`.
   Apply the normal GitOps root, which installs Argo CD and ESO chart `2.15.0`.
   Helm/Kubernetes use short-lived `aws eks get-token` exec authentication.
4. Wait for ESO CRDs, apply ClusterSecretStore, then wait for its Ready condition.
5. Apply data and run/wait for the database setup Job. It generates missing
   passwords, retains existing passwords and refreshes endpoint metadata safely.
6. Apply the application namespace and nineteen-property ExternalSecret, repeat
   the ownership check, and wait for synchronization before reporting ready.

Individual Terraform roots are building blocks, not a substitute for this
orchestration: a raw `gitops apply` installs the controllers but does not run the
database Job or post-CRD manifest stages. These stages are invoked by `session.sh`.
The production overlay also includes the same ExternalSecret for later normal
application GitOps reconciliation. CLOUD-US4 does not deploy the full application
or resolve its unrelated functional prerequisites. Demo integration settings
remain isolated in `eks-demo`; production is not silently weakened.

If an old SealedSecret targets `tiko-secrets`, stop its reconciliation and agree
on a retaining controller hand-off first. The startup guard does not delete or
adopt another controller's Secret automatically. Legacy local lab bundles must
not be applied to the shared EKS namespace.

## Readiness and injection checks in the shared cluster

Use an explicit team kubeconfig/context. These commands print status/references,
not values:

```powershell
kubectl -n external-secrets rollout status deployment/external-secrets
kubectl wait --for=condition=Ready clustersecretstore/aws-secrets-manager --timeout=2m
kubectl -n tiko wait --for=condition=Ready externalsecret/tiko-secrets --timeout=3m
kubectl -n tiko get externalsecret tiko-secrets
```

Review the live Pod Identity association, controller service account and effective
role policies. No static AWS credentials, auth Secret or IRSA serviceAccountRef
belongs in the store. Prove source/Kubernetes/direct validation-pod equality with
the [minimal fixture and verifier](../infra/gitops/platform/secrets-validation/README.md)
in the shared EKS cluster when it is available and that test is authorized. The
verifier uses non-TTY stdin and fixed success output; never manually echo values,
dump Secrets or dump container environments. Its strict metadata baseline applies
to an EKS-only rebuild with source writers paused.

All nine backend Deployment manifests reference the same `tiko-secrets` /
`TIKO_CONTEXT_KEY`. Service owners must additionally record actual process-level
key presence for their approved images/entrypoints, using a value-free check.
Rendered bindings and a dedicated probe are not proof for the nine real service
processes. Do not override entrypoints or require a full functional deployment
solely to claim this evidence. Owner coordination is listed in the
[handoff](cloud-us4-handoff.md#nine-service-owner-coordination).

## Teardown and deferred runtime evidence

After authorization, normal `session.sh down` cleans temporary Kubernetes resources
and destroys data, GitOps, platform and network in reverse order. It refuses legacy
persistent ownership before destructive work. Bootstrap/secrets are excluded;
the same AWS key/containers/values survive. Kubernetes copies disappear with the
cluster. Secret/key storage remains billed. Inspect temporary leftovers with
`session.sh check`; never use `secrets destroy` for a session.

For an EKS-only reconstruction proof, obtain scoped teardown/rebuild approval and
keep network/data as appropriate; do not use full `session.sh down` when keeping
the VPC. Record EKS absence, unchanged source key/ARN/version metadata, then ESO
readiness, a new Kubernetes Secret UID and injection after rebuild. If a full RDS
reconstruction runs DB setup, endpoint metadata may create a new database-secret
version; verify password reuse in memory rather than requiring its JSON version
ID to remain unchanged. Never save password hashes or values as evidence.

Actual synchronization, IAM denials and EKS persistence are awaiting the team's
shared runtime window. Complete these checks there, not by creating a separate
EKS session. The [ESO decision](adr/cloud-us4-external-secrets.md) is proposed for
axis 5 confirmation; Sealed Secrets must not manage the same target concurrently.
