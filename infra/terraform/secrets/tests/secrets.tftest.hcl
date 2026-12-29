# Mocked AWS only: never reads a real account or any secret values.
mock_provider "aws" {
  mock_data "aws_caller_identity" { defaults = { account_id = "111122223333" } }
  mock_data "aws_partition" { defaults = { partition = "aws" } }
  mock_resource "aws_kms_key" {
    defaults = {
      arn    = "arn:aws:kms:eu-north-1:111122223333:key/11111111-2222-3333-4444-555555555555"
      key_id = "11111111-2222-3333-4444-555555555555"
    }
  }
}

run "metadata_only_encrypted_containers" {
  assert {
    condition = toset(values(output.database_secret_names)) == toset([
      "tiko/db/platform", "tiko/db/queue", "tiko/db/appointments", "tiko/db/keycloak"
    ])
    error_message = "Database secret names must survive recreation and match db-setup."
  }
  assert {
    condition = alltrue([
      for s in concat(values(aws_secretsmanager_secret.database), values(aws_secretsmanager_secret.application)) :
      s.kms_key_id == output.kms_key_arn && s.recovery_window_in_days == 30 && s.tags.lifecycle == "persistent"
    ])
    error_message = "Every secret must use the persistent KMS key and retain recovery protection."
  }
  assert {
    condition     = length(output.eso_secret_arns) == 6 && aws_kms_key.secrets.enable_key_rotation
    error_message = "ESO may read exactly the six application containers; rotate their key."
  }
  assert {
    condition     = aws_kms_alias.secrets.name == "alias/tiko-data"
    error_message = "Preserve the original alias and key identity during ownership migration."
  }
}
