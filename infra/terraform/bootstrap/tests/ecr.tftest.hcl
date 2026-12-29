# Permanent image registry (A2-5, CYBER-629). No AWS access: fake keys, plan only. Run with `terraform test`.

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

run "images_outlive_the_sessions" {
  command = plan
  assert {
    condition     = alltrue([for r in aws_ecr_repository.image : !r.force_delete])
    error_message = "the tags written in Git must keep pointing to an image: never delete a repository that holds images"
  }
  assert {
    condition     = aws_kms_key.images.deletion_window_in_days == 30 && aws_kms_key.images.enable_key_rotation
    error_message = "the key of the images is permanent: 30 days to cancel a deletion, yearly rotation"
  }
}
