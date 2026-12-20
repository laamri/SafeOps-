# network

VPC, 2 zones, public/private/data subnets, internet gateway, NAT, VPC endpoints.

Jira: CYBER-623, A2-3

Status: applied, tested and destroyed on AWS on 2026-12-12 (`docs/couts.md`).

## What it creates

Module `terraform-aws-modules/vpc/aws` plus a few resources:

| Subnets (per zone) | Range with the default `10.0.0.0/16` | Used by | Internet |
|---|---|---|---|
| public | `10.0.0.0/24`, `10.0.1.0/24` | load balancers, NAT gateway | in and out |
| private | `10.0.16.0/20`, `10.0.32.0/20` | EKS nodes and pods (VPC CNI: one VPC address per pod) | out, through the NAT |
| database | `10.0.10.0/24`, `10.0.11.0/24` | RDS (subnet group `tiko`) | none |

- **One NAT gateway** for the whole VPC, to limit the cost. If its zone fails, the private subnets lose
  their Internet access: no network high availability, to state in the report's limits.
- **S3 gateway endpoint** (free): image layers pulled from ECR and the Terraform state do not go
  through the NAT gateway, which bills every GB.
- **Security groups**: the default one of the VPC allows nothing. `tiko-alb` is the only group open
  to the Internet, on 80 and 443; it can only reach addresses inside the VPC.
- **EKS tags**: `kubernetes.io/role/elb` on the public subnets, `kubernetes.io/role/internal-elb` on
  the private ones (discovery by the AWS Load Balancer Controller).
- **Flow logs**: off by default (`enable_flow_logs`), CloudWatch Logs bills each GB ingested.

The public load balancer is not created here but in the edge root, which uses the output
`alb_security_group_id`.

The NAT gateway and its public IPv4 address are billed by the hour: destroy this root after each
session (A2-9).

## Run it

Needs the bootstrap root applied and `../backend.hcl` written.

```sh
cd infra/terraform/network
terraform init -backend-config=../backend.hcl
terraform plan
terraform apply
```

## Test (A2-3)

- `terraform plan` clean, Checkov passes.
- No inbound `0.0.0.0/0` rule except `tiko-alb` on 80 and 443:
  `aws ec2 describe-security-groups --filters Name=vpc-id,Values=<vpc_id> --query "SecurityGroups[].[GroupName,IpPermissions]"`.
- After `terraform destroy`, the console shows no NAT gateway or Elastic IP left.
