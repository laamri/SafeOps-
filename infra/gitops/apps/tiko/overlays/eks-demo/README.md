# EKS demonstration profile

Prepared configuration, not deployed. This composes the **existing prod overlay**,
existing services, persistent Secrets Manager objects, ESO and RDS model. It is
not another Terraform environment, AWS account, cluster or namespace.

Production integration settings stay in prod. This explicit overlay changes:

| Setting | eks-demo | prod retained |
| --- | --- | --- |
| Payments | Fake provider; empty Stripe properties | Stripe TEST credentials required by current app |
| Organization email | Simulated outbox; SMTP host/from empty | SES with real SMTP credentials |
| Keycloak SMTP | Empty config; bootstrap clears stale SMTP settings | Configured from SES properties |
| Broker | Same RabbitMQ (`base/rabbitmq`), port 5672, authenticated internal AMQP, SSL explicitly off | Same in-cluster RabbitMQ (no Amazon MQ) |
| Public access | Existing HTTPS ALB ingress, approved domains/ACM still needed | Same existing public architecture |
| Databases | Existing RDS setup Job, verify-full + public RDS CA | Same strengthened TLS |

All 19 ExternalSecret mappings are inherited unchanged. The optional property
names must exist as empty strings when disabled, rather than be omitted. The
five DB values (host included) remain the Job's responsibility; the complete ExternalSecret cannot
be Ready until those exist. A context-only ESO test does not require this full overlay.

Keycloak still requires verified email and the gateway still enforces it. With
SMTP disabled, native Keycloak email verification/reset/self-registration cannot
be demonstrated end to end. Use the application's simulated-email signup flow
or separately approved pre-verified test identities. This overlay does not bypass
email verification, change roles or create test accounts. Enabling a Mailpit
capture path would be a separate explicit mode, not a silent fallback to email.

The old standalone RabbitMQ file was moved into `base/rabbitmq/` with its own
Kustomization so it can be reused without copying it or disabling Kustomize's
load restrictions. Its existing 1-GiB PVC requires an approved/default EBS CSI
StorageClass; account for that volume before deployment. No broker management UI
or public broker port is exposed. A dedicated namespace-only service account has
no API token or AWS identity.

This profile removes the Stripe/SMTP Internet-egress policies, while
retaining default deny, namespace service paths, RDS egress and existing ALB rules.
Internal AMQP and Keycloak HTTP use the existing trusted pod-network model;
they are not claimed to be TLS-encrypted. Prod uses the same in-cluster broker.

Resolve the inherited RDS endpoint, domains, ACM ARN and ECR image/tag placeholders
before a separately approved deployment. This is a full application profile and
would need EKS capacity, RDS, images, ALB and storage; it is not the cheaper minimal
context-only ESO probe. Do not run `session.sh up` on this review's approval.

Prod and demo have the same namespace/object identities and are mutually exclusive
profiles. Never apply eks-demo to a production cluster. Review the intended EKS
account/cluster/environment and rendered diff before any future apply.

Read-only render:

```powershell
kubectl kustomize infra/gitops/apps/tiko/overlays/eks-demo
```

See the [delivery and acceptance handoff](../../../../../../docs/cloud-us4-handoff.md).
