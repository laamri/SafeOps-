# CLOUD-US4 / CYBER-598: metadata only. Secret values are never Terraform inputs,
# resources, data sources or outputs; the setup job/operator writes them directly to AWS.
provider "aws" {
  region = var.region
  default_tags {
    tags = {
      project   = var.project
      owner     = var.owner
      env       = var.env
      lifecycle = "persistent"
    }
  }
}

data "aws_caller_identity" "current" {}
data "aws_partition" "current" {}

resource "aws_kms_key" "secrets" {
  description             = "Persistent encryption key for ${var.project} secrets and database"
  enable_key_rotation     = true
  deletion_window_in_days = 30
  # AWS account delegation policy: IAM grants decide which principals can use this key.
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "AccountAdministersKeyThroughIam"
      Effect    = "Allow"
      Principal = { AWS = "arn:${data.aws_partition.current.partition}:iam::${data.aws_caller_identity.current.account_id}:root" }
      Action    = "kms:*"
      Resource  = "*" # In a key policy, this means this key only.
    }]
  })
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_kms_alias" "secrets" {
  # Preserve the existing data-root alias when migrating; no ciphertext needs re-encryption.
  name          = "alias/${var.project}-data"
  target_key_id = aws_kms_key.secrets.key_id
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_secretsmanager_secret" "database" {
  for_each                = var.database_keys
  name                    = "${var.project}/db/${each.key}"
  description             = "Persistent database login; value maintained by the db-setup job"
  kms_key_id              = aws_kms_key.secrets.arn
  recovery_window_in_days = 30
  tags                    = { project = var.project, lifecycle = "persistent" }
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_secretsmanager_secret" "application" {
  for_each                = toset(["application", "ses"])
  name                    = "${var.project}/production/${each.key}"
  description             = "Persistent ${each.key} JSON; populated outside Terraform and Git"
  kms_key_id              = aws_kms_key.secrets.arn
  recovery_window_in_days = 30
  tags                    = { project = var.project, lifecycle = "persistent" }
  lifecycle {
    prevent_destroy = true
  }
}
