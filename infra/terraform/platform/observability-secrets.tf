# CYBER-632: lets ESO also read the observability secrets (Grafana admin login).
# Separate policy: the application allowlist in external-secrets.tf does not change.
locals {
  # Empty until the persistent root `secrets` is applied with observability.tf, so that `session.sh up` still works.
  observability_secret_arns = try(data.terraform_remote_state.secrets.outputs.observability_secret_arns, [])
}

resource "aws_iam_role_policy" "external_secrets_observability" {
  count = length(local.observability_secret_arns) > 0 ? 1 : 0

  name = "read-observability-secrets"
  role = aws_iam_role.external_secrets.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ReadOnlyTheObservabilitySecrets"
        Effect   = "Allow"
        Action   = ["secretsmanager:GetSecretValue", "secretsmanager:DescribeSecret"]
        Resource = local.observability_secret_arns
      },
      {
        Sid      = "DecryptOnlyTheseSecretsThroughSecretsManager"
        Effect   = "Allow"
        Action   = ["kms:Decrypt"]
        Resource = [data.terraform_remote_state.secrets.outputs.kms_key_arn]
        Condition = {
          StringEquals = {
            "kms:ViaService"                  = "secretsmanager.${var.region}.${data.aws_partition.current.dns_suffix}"
            "kms:EncryptionContext:SecretARN" = local.observability_secret_arns
          }
        }
      },
    ]
  })
}
