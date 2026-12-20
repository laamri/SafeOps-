# platform

EKS cluster with its nodes, and the private image registry (ECR).

Jira: A2-7 (CYBER-588), A2-5 (CYBER-586), used by CYBER-629

Status: applied, tested and destroyed on AWS on 2026-12-12 (`docs/couts.md`). Needs the network root.

## What it creates

- EKS `tiko`, Kubernetes 1.36, standard support only. Kubernetes secrets encrypted with KMS, control plane
  logs `api`, `audit` and `authenticator` kept 7 days.
- Kubernetes API reachable from the addresses of `api_allowed_cidrs` only, and from inside the VPC.
- 2 nodes in the private subnets. Every new EBS volume of the Region is encrypted, those of the pods included.
- Add-ons: VPC CNI (applies the NetworkPolicies), CoreDNS, kube-proxy, Pod Identity agent, EBS driver with a
  default StorageClass (RabbitMQ volume).
- 10 ECR repositories `tiko/<image>`: immutable tags, scan on push, KMS, last 20 images kept.

## Differences with the Jira tasks

- Nodes: `m7i-flex.large` instead of `t3.medium`, which is not in the Free Plan list of the account (checked on
  2026-12-12, command in `docs/acces-eks.md`).
- IRSA: off by default (`enable_irsa`). It needs an OIDC provider, and the account shows no "Identity providers"
  page. Pods get their AWS role through EKS Pod Identity: the EBS driver here, the setup job in the data root.

## Scan exceptions

`trivy fs --scanners misconfig` (job `trivy-fs` of the CI) also scans the EKS registry module it
downloads. Two CRITICAL findings of that module are accepted in `.trivyignore.yaml`, each with its
reason and a review date of 2027-06-30:

- `AVD-AWS-0040`, public access to the Kubernetes API: wanted here, and limited to
  `api_allowed_cidrs` (the variable refuses an empty list and any block larger than /16).
- `AVD-AWS-0104`, open egress of the node security group: rule `egress_all` of the module; the
  nodes reach ECR, the EKS API, STS and the package repositories through the NAT gateway.

Nothing of this root is excluded: both exceptions are tied to the file of the module that reports
them.

## Run it

```sh
cd infra/terraform/platform
cp example.tfvars terraform.tfvars        # git-ignored: public addresses of the team
terraform init -backend-config=../backend.hcl
terraform plan
terraform apply
```

Access to the cluster: `docs/acces-eks.md`. The data root then needs two outputs:
`cluster_name` (`eks_cluster_name`) and `node_security_group_id` (`eks_node_security_group_id`).

The cluster, the nodes and the NAT gateway are billed by the hour: run `terraform destroy` at the end of each
session, after deleting the Kubernetes volumes and load balancers (otherwise they stay billed). The images are
deleted too: the CI must push them again before the next session.

## Test

- `terraform test`, after `terraform init -backend=false`: no AWS account needed.
- A2-7: `kubectl get nodes` shows 2 nodes `Ready`, then `terraform destroy` ends without error.
- A2-5: pushing the same tag twice is refused (`ImageTagAlreadyExistsException`).
