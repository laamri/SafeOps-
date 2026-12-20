# Rights of the CI user (A2-4). No AWS access: fake keys, plan only. Run with `terraform test`.

provider "aws" {
  region                      = "eu-north-1"
  access_key                  = "test"
  secret_key                  = "test"
  skip_credentials_validation = true
  skip_requesting_account_id  = true
  skip_metadata_api_check     = true
}

override_data {
  target = data.aws_caller_identity.current
  values = { account_id = "111122223333" }
}

variables {
  budget_alert_emails = ["team@example.com"]
}

run "ci_only_pushes_project_images" {
  command = plan

  assert {
    condition = alltrue([
      for s in jsondecode(aws_iam_policy.ecr_push.policy).Statement :
      alltrue([for a in flatten([s.Action]) : startswith(a, "ecr:") && !can(regex("Delete|Create|Policy|\\*", a))])
    ])
    error_message = "the CI may only push images: no deletion, no other service"
  }
  assert {
    condition = alltrue([
      for s in jsondecode(aws_iam_policy.ecr_push.policy).Statement :
      s.Resource == "arn:aws:ecr:eu-north-1:111122223333:repository/tiko/*" if s.Sid != "LogInToEcr"
    ])
    error_message = "images may only be pushed to the tiko/ repositories"
  }
}

run "no_user_no_attachment" {
  command = plan
  variables { ci_user_name = "" }
  assert {
    condition     = length(aws_iam_user_policy_attachment.ci_ecr_push) == 0
    error_message = "an empty ci_user_name must attach nothing"
  }
}
