# CLOUD-US4: AWS Secrets Manager and External Secrets Operator

Status: implementation choice authorized by the project owner; confirmation with
axis 5 is pending. This document does not claim team signoff.

Keep the existing TIKO Terraform architecture. A persistent `secrets` state owns
one rotating KMS key, its alias and six Secrets Manager containers. Temporary
platform state owns EKS and the ESO Pod Identity role/association. Destroying a
cluster must not destroy or recreate the AWS source objects. Terraform owns no
secret versions or confidential values.

| Criterion | External Secrets Operator | Sealed Secrets |
| --- | --- | --- |
| Source of truth | Existing KMS-encrypted AWS Secrets Manager objects | Encrypted SealedSecret manifests plus the controller's private sealing keys |
| Reconstruction | New controller identity reads the retained AWS versions | Existing ciphertext needs the corresponding sealing key restored |
| AWS identity | EKS Pod Identity supplies temporary credentials | No AWS reader is required solely to decrypt SealedSecrets |
| Fit for this story | Directly satisfies AWS source retention and synchronization | Requires another key-backup/recovery process and does not itself provide the requested AWS source of truth |

Choose ESO for this AWS implementation. Keep only references and property names
in Git. Restrict its role to exact secret ARNs and KMS decrypt through Secrets
Manager with the expected encryption contexts. Do not enable PushSecret or give
the controller secret-writing permissions. The ClusterSecretStore permits the
application namespace; workload service accounts do not inherit the ESO AWS role.

The tradeoff is dependence on AWS API connectivity, IAM and a running controller.
Kubernetes Secret copies still require RBAC and encryption safeguards. Environment
variables already read by a process do not change when ESO updates a Secret;
rotation requires an explicit service rollout. Sealed Secrets remains a valid
choice for other requirements, but it is not introduced alongside ESO here.

Axis 5 should confirm this choice, namespace/read scope, responsibility for source
updates and rotation, and the recovery procedure. Record the reviewer/date when
confirmation is obtained; do not mark CLOUD-US4 Done from this proposal alone.

References: [ESO AWS provider and authentication](https://external-secrets.io/latest/provider/aws-secrets-manager/),
[Sealed Secrets recovery and key management](https://github.com/bitnami/sealed-secrets).
