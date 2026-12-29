# bootstrap

Budget alerts, remote state (S3 + locking) and the rights of the CI. Created first, by hand once,
then managed by Terraform. Never destroyed with the rest of the environment.

Jira: CYBER-624, CYBER-623 (DNS zone and certificate), CYBER-634 (sending domain), A2-1, A2-2, A2-4, A2-5 (images)

Status: applied on 2026-12-12. Rights of the CI (A2-4): an IAM user with an access key instead of the OIDC role,
because the project account has no "Identity providers" page. DNS zone and certificate: active since 2026-12-13.
Sending domain: applied on 2026-12-16. Image registry: moved here from `platform` on 2026-12-20, not applied yet.

## What it creates

- Monthly cost budget `tiko-monthly` (default 50 USD), e-mail alerts at 50, 80 and 100 %. It is created
  before any other resource: the KMS key and the bucket depend on it. Usage paid by the Free Tier
  credits is counted (`include_credit = false`), otherwise the alerts would stay silent while the
  credits run out.
- S3 bucket `tiko-tfstate-<account-id>`: versioned, encrypted with its own KMS key, public access
  blocked, TLS only, old state versions deleted after 90 days. Bucket and key have `prevent_destroy`.
- KMS key `alias/tiko-tfstate`, with yearly rotation.
- Route 53 public zone, only when `domain_name` is set. It stays here because a recreated zone gets new
  name servers, which would break the delegation at the registrar. `prevent_destroy` is on.
- With the zone, the free public certificate of the domain and of `*.<domain>` (ACM), and its validation record. Issued
  once here, so that a session never waits for the DNS.
- With the zone, the domain in Amazon SES, its 3 DKIM records and a DMARC record (`p=none` for now), so that the
  platform can send e-mails from `no-reply@<domain>`. The SMTP user is not managed here: see `docs/aws-setup.md`.
- Policy `tiko-ecr-push`, attached to the existing IAM user of GitHub Actions (`ci_user_name`): push images to
  the `tiko/*` repositories, nothing else. The user and its key are not managed here, so that the key is never in
  the state. See `docs/aws-setup.md`.
- 10 ECR repositories `tiko/<image>` and their KMS key `alias/tiko-images`: immutable tags, scan on push, last
  20 images kept. Permanent (`prevent_destroy`, `force_delete = false`): the image tags written in Git by the GitOps
  pull requests keep pointing to an image after a session, and the CI can push outside a session. Argo CD finds
  the repositories by their name, so their address, which contains the account id, stays out of Git.
- No DynamoDB table: the other roots lock with `use_lockfile = true` (Terraform 1.10+).

Cost: the two KMS keys (about 1 USD each), the DNS zone (0.50 USD) and the image storage (0.10 USD per GB) are billed monthly; the budget and the S3 storage of the state are negligible.
See `docs/aws-setup.md` (region, access, budget, tags, permanent resources).

## Run it (once)

Region: the Tiko project account is in eu-north-1 (assigned by AWS, cannot be changed). Check it in
AWS Settings > Project > Overview > Region and set `region` if it differs.

```sh
cd infra/terraform/bootstrap
cp example.tfvars terraform.tfvars        # git-ignored: put the team's addresses here
terraform init
terraform plan
terraform apply
terraform output -raw backend_hcl > ../backend.hcl   # git-ignored, used by the other roots
```

On Windows PowerShell 5.1, `>` writes UTF-16, which Terraform cannot read: use
`terraform output -raw backend_hcl | Out-File -Encoding ascii ..\backend.hcl`.

The state of this root stays local (`terraform.tfstate`, git-ignored): keep it safe. To move it into
the bucket afterwards, add `backend "s3" { key = "bootstrap/terraform.tfstate" }` to `versions.tf`
and run `terraform init -backend-config=../backend.hcl -migrate-state`.

Never run `terraform destroy` here while other roots keep their state in the bucket.

## Domain

Once the domain is bought, set `domain_name` in `terraform.tfvars` and apply again. Copy the 4 servers of
`terraform output domain_name_servers` to the registrar (custom name servers), then check with
`nslookup -type=NS <domain>`.

AWS issues the certificate by itself once these servers are active. It must happen within 72 hours, otherwise the request
fails and must be made again (`terraform apply -replace='aws_acm_certificate.main[0]'`). To check:

```sh
aws acm list-certificates --query 'CertificateSummaryList[].[DomainName,Status]' --output text
```

## Test

- A2-1: with `monthly_budget_usd = 1`, the alert e-mail arrives (AWS evaluates budgets a few times a
  day). Set the real amount back afterwards.
- CYBER-623, CYBER-634, A2-4: `terraform test`, without AWS account. On AWS: the CI pushes an image to `tiko/api-gateway`, and
  `aws eks list-clusters` with the same key is refused.
- CYBER-634, on AWS: `aws sesv2 get-email-identity --email-identity <domain> --query VerificationStatus` answers
  `SUCCESS`, and a test e-mail shows `dkim=pass` and `dmarc=pass` (`docs/aws-setup.md`, E-mails).
- A2-2: the bucket holds `network/terraform.tfstate` once the network root is applied. While a
  `terraform apply` waits for its confirmation in one terminal, a `terraform plan` of the same root in
  another terminal fails with "Error acquiring the state lock".
