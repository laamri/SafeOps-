# tiko-infra

Terraform for the Tiko AWS environment (EKS, RDS, network, edge, security).
Created for jury sessions and destroyed afterwards to control cost.

## Rules
- No secret value in Git. Secrets live in AWS Secrets Manager; Terraform only creates the empty shell.
- Changes go through pull requests. Only one pipeline (or one person) runs `terraform apply`.
- State is remote (S3 + locking). Never commit `*.tfstate` or `*.tfvars`.
- The environment must be destroyable: test `destroy` early (CYBER-624).

## Layout
Each folder is one Terraform root. See its README for scope and linked Jira tickets.
Order of creation: bootstrap (budget alerts first, then the state bucket), persistent secrets,
network, platform, data, edge, gitops, security, wazuh. **Bootstrap, secrets and security survive sessions.**
See [CLOUD-US4](secrets/README.md) before applying or destroying an existing environment:
older data states must hand off their KMS key and secret containers without deletion.
`session.sh up` and `session.sh down` create and destroy network, platform, data, edge and gitops in the right order, and
`session.sh check` lists temporary leftovers and reports retained secret containers separately:
see `docs/couts.md`. Only temporary roots may be added to its `roots` list and to `up`.
The other roots share the backend settings in `backend.hcl` (git-ignored), written from the
bootstrap outputs: `terraform init -backend-config=../backend.hcl` (see `backend.hcl.example`).

[CLOUD-US4 team deployment](../../docs/cloud-us4-deploy.md) describes reuse of the
existing persistent resources and the automatic ESO/CRD/store/DB/ExternalSecret
sequence in `session.sh up`. It checks operator-secret initialization before
infrastructure applies and refuses a competing Sealed Secrets target. Raw root
applies do not substitute for the post-CRD/setup orchestration.

## Account
The Tiko project account uses the new AWS experience on the Free Plan: its Region is assigned by
AWS from the contact country (eu-north-1 for a Moroccan address: confirm in AWS Settings > Project >
Overview > Region) and cannot be changed; GuardDuty is not available; the 100 USD of
credits are shared with another project and the Free Plan ends when they run out.
Details in `docs/aws-setup.md`.

## Open decisions (see the team guide)
Cosign mode, Wazuh sizing.
