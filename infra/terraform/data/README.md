# data

RDS PostgreSQL with one isolated database per service. Its KMS key and application
credential containers now belong to the independent [persistent secrets root](../secrets/README.md).
Read its migration section before using an existing data state.

Jira: CYBER-625 (the other application secrets are CYBER-626)

Status: applied, tested and destroyed on AWS on 2026-12-12 (`docs/couts.md`). Needs the network root;
needs the cluster (platform root) before anything can connect.

## What it creates

- RDS PostgreSQL 17 `tiko`: single-AZ, 20 GB, encrypted, not public, TLS required.
- Security group: port 5432 from the EKS nodes only. Without `eks_node_security_group_id` it stays closed.
- Reuses the persistent KMS key and four credential containers; this root does not create/delete them.
- IAM role of the setup job (EKS Pod Identity, no OIDC provider).

| Service | Database | User | Secret |
|---|---|---|---|
| organization-service | `platform` | `platform` | `tiko/db/platform` |
| queue-service | `tiko` | `tiko` | `tiko/db/queue` |
| appointment-service | `appointments` | `appointments` | `tiko/db/appointments` |
| Keycloak | `keycloak` | `keycloak` | `tiko/db/keycloak` |

CYBER-625 calls the second one "queue": the application has always named it `tiko`.

The other services (api-gateway, ticket, user, estimation, notification) have no database. onboarding-service has
none either, but contains a separate one-shot command that creates databases per organization
(`docs/provisionnement-tiko.md`). It needs an administrator login and is not covered here.

Each secret is a JSON object: `engine`, `host`, `port`, `dbname`, `username`, `password`.

## Free Plan limits

Reported by other projects, not found in the AWS documentation: only `micro` classes, and at most 1 day of
backups (`FreeTierRestrictionError` above). The defaults follow them (`db.t4g.micro`, `backup_retention_days = 1`).

## Run it

After the network and platform roots:

```sh
cd infra/terraform/data
terraform init -backend-config=../backend.hcl
terraform apply \
  -var eks_cluster_name="$(terraform -chdir=../platform output -raw cluster_name)" \
  -var eks_node_security_group_id="$(terraform -chdir=../platform output -raw node_security_group_id)"
kubectl apply -k ../../gitops/platform/db-setup
kubectl -n db-setup wait --for=condition=complete job/db-setup --timeout=10m
```

The cluster needs the `eks-pod-identity-agent` add-on. To run the job again, delete it first
(`kubectl -n db-setup delete job db-setup`): existing passwords and data are kept.

`terraform destroy` deletes the database and its backups, without a final snapshot.
The RDS-managed master credential disappears with RDS. The persistent KMS key and
four service credential containers stay; the setup job reuses passwords on the next
session and updates endpoint metadata. Database contents still do not survive.

## Test

- `terraform test` in this folder, after `terraform init -backend=false`: no AWS account needed.
- `bash infra/gitops/platform/db-setup/test.sh`: the setup job on a real local PostgreSQL, with Docker only.
- On AWS, to do once the cluster exists: the job completes, and a service login is refused on another database.
