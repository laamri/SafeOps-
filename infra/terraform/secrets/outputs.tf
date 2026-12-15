# Metadata only. Consumers never read SecretString through Terraform.
output "kms_key_arn" {
  value = aws_kms_key.secrets.arn
}

output "kms_key_id" {
  value = aws_kms_key.secrets.key_id
}

output "database_secret_names" {
  value = { for key, secret in aws_secretsmanager_secret.database : key => secret.name }
}

output "database_secret_arns" {
  value = { for key, secret in aws_secretsmanager_secret.database : key => secret.arn }
}

output "eso_secret_arns" {
  description = "Exact allowlist for the temporary ESO reader role; excludes the RDS master secret"
  value = concat(
    [for secret in aws_secretsmanager_secret.database : secret.arn],
    [for secret in aws_secretsmanager_secret.application : secret.arn],
  )
}
