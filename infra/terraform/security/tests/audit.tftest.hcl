# Audit trail (CYBER-587). No AWS access: fake keys, plan only. Run with `terraform test`.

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

run "trail_covers_every_region_and_is_signed" {
  command = plan

  assert {
    condition     = aws_cloudtrail.audit.is_multi_region_trail && aws_cloudtrail.audit.include_global_service_events && aws_cloudtrail.audit.enable_log_file_validation && aws_cloudtrail.audit.enable_logging
    error_message = "the trail must record every Region and sign its log files"
  }
}

run "object_events_only_for_the_state_bucket" {
  command = plan

  assert {
    condition = flatten([
      for s in aws_cloudtrail.audit.advanced_event_selector :
      [for f in s.field_selector : f.starts_with if f.field == "resources.ARN"]
    ]) == ["arn:aws:s3:::tiko-tfstate-111122223333/"]
    error_message = "object events are billed: only the Terraform state bucket, never the audit bucket (endless loop)"
  }
}

run "bucket_is_closed" {
  command = plan

  assert {
    condition     = alltrue([for k in ["block_public_acls", "block_public_policy", "ignore_public_acls", "restrict_public_buckets"] : aws_s3_bucket_public_access_block.audit[k]])
    error_message = "the audit logs must never be public"
  }
  assert {
    condition = alltrue([
      for s in jsondecode(data.aws_iam_policy_document.audit_bucket.json).Statement :
      s.Principal == { Service = "cloudtrail.amazonaws.com" } && s.Condition.StringEquals["aws:SourceArn"] == "arn:aws:cloudtrail:eu-north-1:111122223333:trail/tiko-audit"
      if s.Effect == "Allow"
    ])
    error_message = "only this trail may write to the bucket"
  }
}

run "retention_not_shorter_than_the_event_history" {
  command = plan
  variables { audit_retention_days = 30 }
  expect_failures = [var.audit_retention_days]
}
