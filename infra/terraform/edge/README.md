# edge

Public entrance of the platform: DNS records, load balancer with HTTPS, WAF, and the controller that puts the pods
behind it.

Jira: CYBER-623

Status: written and tested without AWS, not applied yet. Needs the network and platform roots, and the certificate of
bootstrap (so the domain must be bought).

## What it creates

- Load balancer `tiko-public` in the public subnets. Port 80 only redirects to 443. Certificate issued by ACM in
  bootstrap, TLS 1.2 at least.
- DNS records: `maw3id.lat` (portal) and `*.maw3id.lat` (`auth` for Keycloak, and every organization).
- WAF `tiko-public`: AWS rules (bad addresses, known bad inputs, SQL injection, common attacks), 3,000 requests per
  5 minutes and per IP address, and the administration of Keycloak refused.
- Logs of the blocked requests in `aws-waf-logs-tiko`, kept 7 days, without cookies nor tokens.
- AWS Load Balancer Controller 3.7.1 in `kube-system`, with the right to fill the two target groups and nothing else.

## Choices

- The load balancer is created here and not by a Kubernetes Ingress: HTTPS and the WAF cannot be forgotten, the DNS
  records need no second step, and `terraform destroy` always removes it. The pods are attached by the
  TargetGroupBindings of `infra/gitops/apps/tiko/overlays/prod`. An Ingress of class `alb` is refused.
- Only `/realms/tiko/` and `/resources/` of Keycloak are public. Admin console: `kubectl port-forward` (CYBER-631).
- The body size rule of AWS (8 KB) only counts: the payment events of Stripe can be larger.

## Run it

`session.sh up` applies it last, once the certificate is issued, and skips it before that (see `docs/couts.md`). Alone:

```sh
cd infra/terraform/edge
terraform init -backend-config=../backend.hcl
terraform plan
terraform apply
```

It talks to the Kubernetes API: the public address of the machine must be allowed (`docs/acces-eks.md`).

## Test

- `terraform test`, after `terraform init -backend=false`: no AWS account needed.
- On AWS, without the application: `curl -I http://maw3id.lat` answers 301 to HTTPS, `curl -I https://maw3id.lat`
  answers 503 with a valid certificate (no pod yet), `curl -I https://auth.maw3id.lat/admin/` answers 403.
- With the application: the portal opens without a warning, sign-in works, `https://auth.maw3id.lat/admin/` is refused.
