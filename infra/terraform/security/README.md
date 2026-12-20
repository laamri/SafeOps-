# security

Audit trail of the AWS account. Later: SES identity (CYBER-634).

Jira: A2-6 (CYBER-587)

Status: applied and tested on AWS on 2026-12-13. Needs the bootstrap root.

## What it creates

- CloudTrail trail `tiko-audit`: every management event of every Region, signed log files. IAM and sign-in events are
  recorded in us-east-1, which is why the trail covers more than the Region of the project.
- Object events only for the Terraform state bucket, which holds sensitive values: who read, wrote or deleted a state.
- S3 bucket `tiko-audit-<account-id>`: versioned, public access blocked, TLS only, writable by this trail only, logs
  deleted after 365 days (`audit_retention_days`).
- KMS key `alias/tiko-audit`, with yearly rotation, for the log files.

No GuardDuty: the account refuses it (`docs/aws-setup.md`).

**Permanent**, like bootstrap: `session.sh down` does not destroy it, so that the creation and the destruction of the
environment are traced. The bucket and the key have `prevent_destroy`.

Cost: about 1 USD a month for the KMS key. The first copy of the management events is free, object events cost 0.10 USD
per 100,000.

## Run it (once)

```sh
cd infra/terraform/security
terraform init -backend-config=../backend.hcl
terraform plan
terraform apply
```

## Test

- Without AWS: `terraform test`.
- On AWS: `AWS_PROFILE=tiko bash infra/terraform/security/check.sh` creates then deletes a test object in the state
  bucket and waits for both events in the logs (5 to 20 minutes).
- Integrity of the log files, at least one hour after the creation of the trail:
  `aws cloudtrail validate-logs --trail-arn <arn> --start-time <date>`.
