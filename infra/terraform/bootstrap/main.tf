# Remote state for every Terraform root of infra/terraform (A2-2, CYBER-624):
# one S3 bucket, encrypted with its own KMS key, versioned, closed to the public, TLS only.
# Locking is the S3 lock file (use_lockfile = true in each backend), so there is no DynamoDB table.
#
# Never destroyed with the rest: the bucket and the key are protected by prevent_destroy, and
# "make down" (A2-9) only destroys the other roots. They depend on the budget (budget.tf), so the
# budget alerts exist before them.

data "aws_caller_identity" "current" {}

locals {
  # bucket names are global: the account id keeps this one unique
  state_bucket = "${var.project}-tfstate-${data.aws_caller_identity.current.account_id}"
}

data "aws_partition" "current" {}

# Same rule as the AWS default key policy, written out: the account's IAM policies decide who may
# use the key. Without such a statement nobody could manage the key any more.
data "aws_iam_policy_document" "tfstate_key" {
  #checkov:skip=CKV_AWS_356:in a key policy, resource "*" means this key only
  #checkov:skip=CKV_AWS_109:AWS default key policy; access is then granted through IAM in this account only
  #checkov:skip=CKV_AWS_111:AWS default key policy; access is then granted through IAM in this account only
  statement {
    sid       = "AccountAdministersKeyThroughIam"
    effect    = "Allow"
    actions   = ["kms:*"]
    resources = ["*"]

    principals {
      type        = "AWS"
      identifiers = ["arn:${data.aws_partition.current.partition}:iam::${data.aws_caller_identity.current.account_id}:root"]
    }
  }
}

resource "aws_kms_key" "tfstate" {
  description             = "Encrypts the Terraform state of ${var.project}"
  enable_key_rotation     = true
  deletion_window_in_days = 30
  policy                  = data.aws_iam_policy_document.tfstate_key.json

  depends_on = [aws_budgets_budget.monthly]

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_kms_alias" "tfstate" {
  name          = "alias/${var.project}-tfstate"
  target_key_id = aws_kms_key.tfstate.key_id
}

resource "aws_s3_bucket" "tfstate" {
  #checkov:skip=CKV_AWS_144:cross-Region replication is not available in the new AWS experience (one Region per project)
  #checkov:skip=CKV_AWS_18:reads and writes of the state are traced by the CloudTrail trail of the security root (A2-6)
  #checkov:skip=CKV2_AWS_62:no consumer for bucket events; changes to the state are traced by CloudTrail
  bucket = local.state_bucket

  depends_on = [aws_budgets_budget.monthly]

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_ownership_controls" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_versioning" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id

  versioning_configuration {
    status = "Enabled"
  }
}

# keep old state versions 90 days (enough to roll back), then delete them: they are billed as storage
resource "aws_s3_bucket_lifecycle_configuration" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id

  rule {
    id     = "expire-old-state-versions"
    status = "Enabled"

    filter {}

    noncurrent_version_expiration {
      noncurrent_days = 90
    }

    abort_incomplete_multipart_upload {
      days_after_initiation = 7
    }
  }

  depends_on = [aws_s3_bucket_versioning.tfstate]
}

resource "aws_s3_bucket_server_side_encryption_configuration" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm     = "aws:kms"
      kms_master_key_id = aws_kms_key.tfstate.arn
    }
    # fewer KMS requests, so a lower KMS bill
    bucket_key_enabled = true
  }
}

# the state holds sensitive values: refuse any request that is not over TLS
data "aws_iam_policy_document" "tfstate_tls_only" {
  statement {
    sid     = "DenyInsecureTransport"
    effect  = "Deny"
    actions = ["s3:*"]
    resources = [
      aws_s3_bucket.tfstate.arn,
      "${aws_s3_bucket.tfstate.arn}/*",
    ]

    principals {
      type        = "*"
      identifiers = ["*"]
    }

    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }
}

resource "aws_s3_bucket_policy" "tfstate" {
  bucket = aws_s3_bucket.tfstate.id
  policy = data.aws_iam_policy_document.tfstate_tls_only.json

  # the public access block must exist first, or AWS may reject the policy call
  depends_on = [aws_s3_bucket_public_access_block.tfstate]
}
