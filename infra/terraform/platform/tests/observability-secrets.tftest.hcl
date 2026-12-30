# No AWS access: the provider and the network state are mocked. Run with `terraform test`.

mock_provider "aws" {
  mock_data "aws_caller_identity" {
    defaults = { account_id = "111122223333", arn = "arn:aws:sts::111122223333:assumed-role/tester/session" }
  }
  mock_data "aws_partition" { defaults = { partition = "aws", dns_suffix = "amazonaws.com" } }
  mock_data "aws_iam_session_context" { defaults = { issuer_arn = "arn:aws:iam::111122223333:role/tester" } }
  mock_data "aws_iam_policy_document" { defaults = { json = "{}" } }
}

mock_provider "tls" {}
mock_provider "time" {}

override_data {
  target = data.terraform_remote_state.network
  values = { outputs = { vpc_id = "vpc-1", private_subnet_ids = ["subnet-1", "subnet-2"] } }
}

override_data {
  target = data.terraform_remote_state.secrets
  values = { outputs = {
    kms_key_arn = "arn:aws:kms:eu-north-1:111122223333:key/11111111-2222-3333-4444-555555555555"
    eso_secret_arns = [
      "arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/db/platform-123456",
      "arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/production/application-123456"
    ]
  } }
}

variables {
  api_allowed_cidrs = ["203.0.113.10/32"]
}

run "nothing_is_added_before_the_secret_exists" {
  command = plan
  assert {
    condition     = length(aws_iam_role_policy.external_secrets_observability) == 0
    error_message = "without the new output of the secrets state, the session must still start"
  }
}

run "eso_reads_the_grafana_secret_and_nothing_more" {
  command = plan
  override_data {
    target = data.terraform_remote_state.secrets
    values = { outputs = {
      kms_key_arn               = "arn:aws:kms:eu-north-1:111122223333:key/11111111-2222-3333-4444-555555555555"
      eso_secret_arns           = ["arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/production/application-123456"]
      observability_secret_arns = ["arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/observability/grafana-admin-123456"]
    } }
  }
  assert {
    condition = (
      toset(jsondecode(aws_iam_role_policy.external_secrets_observability[0].policy).Statement[0].Action) == toset(["secretsmanager:GetSecretValue", "secretsmanager:DescribeSecret"]) &&
      toset(jsondecode(aws_iam_role_policy.external_secrets_observability[0].policy).Statement[0].Resource) == toset(["arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/observability/grafana-admin-123456"])
    )
    error_message = "read only, on the exact list"
  }
  assert {
    condition = (
      jsondecode(aws_iam_role_policy.external_secrets_observability[0].policy).Statement[1].Action == ["kms:Decrypt"] &&
      toset(jsondecode(aws_iam_role_policy.external_secrets_observability[0].policy).Statement[1].Condition.StringEquals["kms:EncryptionContext:SecretARN"]) == toset(["arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/observability/grafana-admin-123456"])
    )
    error_message = "decrypt only these secrets"
  }
}
