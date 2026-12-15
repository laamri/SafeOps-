<!-- Story CYBER-633 - owner: Hiba -->
# modules/wazuh

Terraform module: a single-node Wazuh (manager + indexer + dashboard) on a private EC2 instance, reached by the
Wazuh agents of the EKS cluster through an internal Network Load Balancer.

Jira: CYBER-633 (Wazuh part). Agents: `infra/gitops/security/wazuh-agent`.

Status: written and validated locally (`fmt`, `validate`, tflint, checkov). **Never applied, never planned**
(no AWS credentials in this environment). Not yet called by the `infra/terraform/wazuh` root.

## Architecture

```text
 VPC (network root, Maryam)                     private subnets only, no public IP anywhere
 ┌──────────────────────────────────────────────────────────────────────────────────────────┐
 │  EKS nodes (SG: eks_node_security_group_id)                                               │
 │   └─ wazuh-agent pod (DaemonSet, one per node)                                            │
 │          │ TCP 1514 events / 1515 enrollment                                              │
 │          ▼                                                                                │
 │  Internal NLB  (SG "<prefix>-nlb": in 1514/1515 from the node SG only)                    │
 │          │ TCP 1514 / 1515 (client IP preserved)                                          │
 │          ▼                                                                                │
 │  EC2 "<prefix>-manager"  (SG "<prefix>-instance": in 1514/1515 from the NLB SG only)      │
 │    Amazon Linux 2023, IMDSv2, encrypted gp3, no SSH key, no port 22                       │
 │    Wazuh 4.14.11 all-in-one: manager :1514/:1515/:55000, indexer :9200, dashboard :443    │
 │          │ HTTPS 443 out: packages.wazuh.com, AL2023 repos, SSM, Secrets Manager          │
 │          ▼  (through the NAT gateway or VPC endpoints of the network root)                │
 └──────────────────────────────────────────────────────────────────────────────────────────┘
 Admin ── aws ssm start-session (port forwarding) ──► instance :443 / :55000   (never through the NLB)
 Instance ── PutSecretValue ──► Secrets Manager "<prefix>/credentials", "<prefix>/agent-enrollment"
```

## Ports

| Port | Component | Reachable from | Through |
|---|---|---|---|
| 1514/TCP | manager, agent events | EKS nodes (node SG) | internal NLB |
| 1515/TCP | manager, agent enrollment (password required) | EKS nodes (node SG) | internal NLB |
| 55000/TCP | Wazuh API | admins only | SSM port forwarding, no NLB listener, no SG rule |
| 443/TCP | Wazuh dashboard | admins only | SSM port forwarding, no NLB listener, no SG rule |
| 9200, 9300 | indexer | the instance itself | not exposed |
| 22 | SSH | nobody | no key pair, no SG rule |

## Key choices

- **All-in-one on `t3.large` (2 vCPU, 8 GiB)**: the smallest size that fits the manager, the indexer (OpenSearch,
  4 GiB heap) and the dashboard; the installer refuses less than 4 GiB of RAM. Enough for the jury demo
  (one agent per node). For a real load, move the indexer to its own nodes or use `m7i.xlarge` and more.
  A manager-only instance would be lighter but then there is no dashboard to show the alerts.
- **Pinned version**: user data downloads `https://packages.wazuh.com/4.14/wazuh-install.sh` and checks its SHA-256
  and the version written inside (`4.14.11`). That URL always serves the latest patch: when Wazuh publishes 4.14.12
  the check fails at boot on purpose. Update `wazuh_version` and `wazuh_install_script_sha256` together.
- **No secret in Terraform**: the two Secrets Manager secrets are empty shells. At the end of the install the instance
  writes the generated passwords there (its role can only `PutSecretValue` on those two ARNs), then deletes them from
  the disk. The installer's password line is masked in `/var/log/wazuh-bootstrap.log` and nothing is written to the
  EC2 console. No output is sensitive because no output contains a secret.
- **Two secrets**: `<prefix>/credentials` (indexer admin, API users: admins only) and `<prefix>/agent-enrollment`
  (read by External Secrets for the agents). The cluster never gets read access to the admin passwords.
- **Agent enrollment requires a password** (`<use_password>yes</use_password>` + `authd.pass`).
- **Security groups**: the node SG restriction is enforced on the NLB SG. The instance SG references the NLB SG,
  because traffic forwarded by an NLB does not match a rule that references the client's SG.
- The AMI and the user data are in `ignore_changes`: a new AL2023 AMI must not replace a running manager and its data.

## Inputs (main ones)

| Variable | Default | Note |
|---|---|---|
| `vpc_id`, `private_subnet_ids` | — | from the network root (Maryam) |
| `eks_node_security_group_id` | — | from the EKS cluster |
| `instance_type` | `t3.large` | see above |
| `root_volume_size_gb` | `50` | indexer data |
| `kms_key_arn` | `null` | optional CMK for EBS and secrets |
| `https_egress_cidr_blocks` | `["0.0.0.0/0"]` | HTTPS out through NAT (assumption); narrow with VPC endpoints + proxy |
| `nlb_access_logs_bucket` | `null` | optional, from the security root (CYBER-634) |
| `secret_recovery_window_days` | `7` | 0 to destroy and recreate with the same names |

Outputs: `nlb_dns_name`, `instance_id`, `security_group_id`, `nlb_security_group_id`, `credentials_secret_arn`,
`agent_enrollment_secret_name`.

Example call (future `infra/terraform/wazuh/main.tf`):

```hcl
module "wazuh" {
  source                     = "../modules/wazuh"
  vpc_id                     = data.terraform_remote_state.network.outputs.vpc_id             # REPLACE_ME
  private_subnet_ids         = data.terraform_remote_state.network.outputs.private_subnet_ids # REPLACE_ME
  eks_node_security_group_id = data.terraform_remote_state.platform.outputs.node_security_group_id # REPLACE_ME
}
```

## Admin access (SSM only)

```sh
INSTANCE_ID=$(terraform output -raw instance_id)
# Shell on the instance (no SSH):
aws ssm start-session --target "$INSTANCE_ID"
# Dashboard on https://localhost:8443 (user "admin", password in the secret <prefix>/credentials):
aws ssm start-session --target "$INSTANCE_ID" \
  --document-name AWS-StartPortForwardingSession --parameters portNumber=443,localPortNumber=8443
# API on https://localhost:55000:
aws ssm start-session --target "$INSTANCE_ID" \
  --document-name AWS-StartPortForwardingSession --parameters portNumber=55000,localPortNumber=55000
# Install log:
aws ssm start-session --target "$INSTANCE_ID"   # then: sudo tail -f /var/log/wazuh-bootstrap.log
```

Requires the Session Manager plugin for the AWS CLI and the `ssm:StartSession` permission on the instance.

## Not done yet

- Never applied or planned: AWS sizing, install time and cost are not measured.
- `infra/terraform/wazuh` root (backend, provider, remote state of network and platform) is not written: it waits for
  the network and EKS roots.
- No password rotation (checkov CKV2_AWS_57 skipped with that reason): rotating needs `wazuh-passwords-tool` on the
  instance, then `PutSecretValue`.
- Outbound HTTPS of the instance goes to `0.0.0.0/0` by default (`https_egress_cidr_blocks`): Trivy `AVD-AWS-0104`
  is accepted in `.trivyignore.yaml` at the root with that reason. Narrowing it needs VPC endpoints plus a proxy.
- No backup of the indexer data (EBS snapshots or the indexer snapshot API).
- No TLS certificate from a real CA for the dashboard (installer self-signed certificates; access is local only).
- Falco events are not forwarded to Wazuh (Falcosidekick has a Wazuh-compatible output; possible follow-up).
- Single node: if the instance stops, agents buffer then lose events. Acceptable for the demo.

## Dependencies

| Who | Needed |
|---|---|
| Maryam (network, CYBER-623) | VPC id, private subnet ids in 2 zones, a NAT gateway or VPC endpoints (SSM, ssmmessages, ec2messages, Secrets Manager, S3) plus a way to reach `packages.wazuh.com` |
| EKS cluster (platform) | node security group id; the agents' pods must leave with that SG (VPC CNI default, no SG-for-pods on them) |
| Aya (platform, Kyverno / External Secrets) | ClusterSecretStore allowed to read `tiko-wazuh/agent-enrollment` (and not `tiko-wazuh/credentials`); Kyverno exception for the `wazuh-agent` namespace (hostPath, root) |
