# platform

External Secrets, Kyverno policies. Installed by Terraform instead: the EBS CSI driver (`infra/terraform/platform`),
the AWS Load Balancer Controller (`infra/terraform/edge`) and Argo CD (`infra/terraform/gitops`).

Jira: CYBER-626, CYBER-630, A3-2, A3-6

For CLOUD-US4, the existing Terraform GitOps root installs ESO. Normal
`session.sh up` waits for its CRDs, applies `external-secrets/`, waits for the store,
then runs database setup and activates the application ExternalSecret. See the
[team deployment guide](../../../docs/cloud-us4-deploy.md). Other platform
controllers retain their own story scope; this is not a claim that all are deployed.
