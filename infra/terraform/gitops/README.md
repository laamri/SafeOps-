# gitops

Installs Argo CD in the cluster, and the `Application` that deploys Tiko from `infra/gitops/apps/tiko/overlays/prod`.

Jira: A3-2 (CYBER-592), used by CYBER-629

Status: written, not applied yet. Needs the platform root.

## What it creates

- Argo CD v3.5.9 (chart `argo-cd` 10.11.7) in the namespace `argocd`, one replica of each component.
- No public address: `kubectl port-forward` only (CYBER-631).

- The application `tiko`: synchronised with Git, what is removed from Git is removed from the cluster. It adds the
  address of the ECR registry to the images, because it contains the account id: it reads the `tiko/*` repositories
  of `bootstrap` in the account. The tags stay in Git, updated by pull requests.

Argo CD reads the default branch. To deploy another one: `terraform apply -var repository_revision=<branch>`.

Before Tiko can start, it needs:

- image tags that exist in ECR, instead of `REPLACE_WITH_GIT_SHA` in the overlay, written by the GitOps pull request
  of the `images-ecr` workflow (CYBER-629, `docs/ci-cd.md`);
- External Secrets, its `ClusterSecretStore` `aws-secrets-manager`, and the secrets `tiko/production/application` and
  `tiko/production/ses` (CYBER-626);
- the edge root, to be reachable from the internet.

The other `Application` objects (observability, security) are not applied here: replace their placeholders first, then
for example `kubectl apply -f infra/gitops/observability/argocd/`.

## Run it

`session.sh up` applies it last, after the databases and the public entrance (see `docs/couts.md`). Alone:

```sh
cd infra/terraform/gitops
terraform init -backend-config=../backend.hcl
terraform plan
terraform apply
```

It talks to the Kubernetes API: the public address of the machine must be allowed (`docs/acces-eks.md`).

## Access

`terraform output argocd_access_command`, then https://localhost:8080, user `admin`. Password:
`kubectl -n argocd get secret argocd-initial-admin-secret -o jsonpath='{.data.password}'`, encoded in base64.

## Test

`terraform test`, after `terraform init -backend=false`: no AWS account needed.
