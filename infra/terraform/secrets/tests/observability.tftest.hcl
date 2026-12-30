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

run "grafana_admin_is_protected_and_separate" {
  assert {
    condition = (
      keys(aws_secretsmanager_secret.observability) == ["grafana-admin"] &&
      aws_secretsmanager_secret.observability["grafana-admin"].name == "tiko/observability/grafana-admin"
    )
    error_message = "The name must match externalsecret-grafana-admin.yaml."
  }
  assert {
    condition = alltrue([
      for s in values(aws_secretsmanager_secret.observability) :
      s.kms_key_id == output.kms_key_arn && s.recovery_window_in_days == 30 && s.tags.lifecycle == "persistent"
    ])
    error_message = "Same key and recovery protection as the application secrets."
  }
  assert {
    condition     = length(output.observability_secret_arns) == 1 && length(setintersection(output.observability_secret_arns, output.eso_secret_arns)) == 0
    error_message = "The application allowlist must not grow with the observability secrets."
  }
}
