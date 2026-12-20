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

run "images_cannot_be_overwritten" {
  command = plan
  assert {
    condition     = length(aws_ecr_repository.image) == 10 && alltrue([for r in aws_ecr_repository.image : r.image_tag_mutability == "IMMUTABLE" && r.image_scanning_configuration[0].scan_on_push])
    error_message = "A2-5: 9 services and the frontend, immutable tags, scanned on push"
  }
  assert {
    condition     = aws_ecr_repository.image["api-gateway"].name == "tiko/api-gateway"
    error_message = "the manifests expect <registry>/tiko/<service>"
  }
}

run "pod_volumes_are_encrypted" {
  command = plan
  assert {
    condition     = aws_ebs_encryption_by_default.this.enabled
    error_message = "the EBS driver creates volumes in clear without this setting"
  }
}

run "api_is_never_open_to_everyone" {
  command = plan
  variables { api_allowed_cidrs = ["0.0.0.0/0"] }
  expect_failures = [var.api_allowed_cidrs]
}

run "api_needs_an_address" {
  command = plan
  variables { api_allowed_cidrs = [] }
  expect_failures = [var.api_allowed_cidrs]
}

run "api_is_not_opened_in_two_halves" {
  command = plan
  variables { api_allowed_cidrs = ["0.0.0.0/1", "128.0.0.0/1"] }
  expect_failures = [var.api_allowed_cidrs]
}

run "node_count_is_limited" {
  command = plan
  variables { node_count = 10 }
  expect_failures = [var.node_count]
}

run "eso_can_only_read_the_persistent_allowlist" {
  command = plan
  assert {
    condition = (
      toset(jsondecode(aws_iam_role_policy.external_secrets.policy).Statement[0].Action) == toset(["secretsmanager:GetSecretValue", "secretsmanager:DescribeSecret"]) &&
      toset(jsondecode(aws_iam_role_policy.external_secrets.policy).Statement[0].Resource) == toset(data.terraform_remote_state.secrets.outputs.eso_secret_arns)
    )
    error_message = "ESO must not write secrets, list the account or read outside its exact allowlist."
  }
  assert {
    condition = (
      jsondecode(aws_iam_role_policy.external_secrets.policy).Statement[1].Action == ["kms:Decrypt"] &&
      jsondecode(aws_iam_role_policy.external_secrets.policy).Statement[1].Condition.StringEquals["kms:ViaService"] == "secretsmanager.eu-north-1.amazonaws.com" &&
      toset(jsondecode(aws_iam_role_policy.external_secrets.policy).Statement[1].Condition.StringEquals["kms:EncryptionContext:SecretARN"]) == toset(data.terraform_remote_state.secrets.outputs.eso_secret_arns)
    )
    error_message = "Decrypt must be restricted to the persistent secrets through Secrets Manager."
  }
  assert {
    condition = (
      jsondecode(aws_iam_role.external_secrets.assume_role_policy).Statement[0].Condition.StringEquals["aws:RequestTag/kubernetes-namespace"] == "external-secrets" &&
      jsondecode(aws_iam_role.external_secrets.assume_role_policy).Statement[0].Condition.StringEquals["aws:RequestTag/kubernetes-service-account"] == "external-secrets" &&
      aws_eks_pod_identity_association.external_secrets.namespace == "external-secrets"
    )
    error_message = "Only the ESO controller service account may assume its role."
  }
}
