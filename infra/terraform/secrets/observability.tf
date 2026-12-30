# CYBER-632: container of the Grafana admin login. Metadata only: the value is written by hand in AWS
# (infra/gitops/observability/README.md), never by Terraform.
# Kept out of eso_secret_arns: that list is the allowlist of the application only.
resource "aws_secretsmanager_secret" "observability" {
  for_each                = toset(["grafana-admin"])
  name                    = "${var.project}/observability/${each.key}"
  description             = "Persistent ${each.key} JSON; populated outside Terraform and Git"
  kms_key_id              = aws_kms_key.secrets.arn
  recovery_window_in_days = 30
  tags                    = { project = var.project, lifecycle = "persistent" }
  lifecycle {
    prevent_destroy = true
  }
}

output "observability_secret_arns" {
  description = "Observability secrets ESO may read, in addition to eso_secret_arns"
  value       = [for secret in aws_secretsmanager_secret.observability : secret.arn]
}
