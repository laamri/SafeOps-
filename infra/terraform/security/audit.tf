# A2-6 (CYBER-587): who did what in the AWS account.
# One CloudTrail trail for every Region, signed log files, kept in a bucket of their own.
#
# Not part of a session: this root stays when the environment is destroyed, so that the creation and the
# destruction of the environment are traced too. The bucket and the key are protected by prevent_destroy.
# No GuardDuty: the account refuses it (docs/aws-setup.md).

data "aws_caller_identity" "current" {}

data "aws_partition" "current" {}

locals {
  account   = data.aws_caller_identity.current.account_id
  partition = data.aws_partition.current.partition

  # names written out: the bucket and key policies must name the trail before it exists
  trail_name = "${var.project}-audit"
  trail_arn  = "arn:${local.partition}:cloudtrail:${var.region}:${local.account}:trail/${local.trail_name}"

  bucket     = "${var.project}-audit-${local.account}"
  bucket_arn = "arn:${local.partition}:s3:::${local.bucket}"

  # bucket of the bootstrap root (same rule for its name)
  state_bucket_arn = "arn:${local.partition}:s3:::${var.project}-tfstate-${local.account}"
}

# ---------------------------------------------------------------- key

data "aws_iam_policy_document" "audit_key" {
  #checkov:skip=CKV_AWS_356:in a key policy, resource "*" means this key only
  #checkov:skip=CKV_AWS_109:AWS default key policy; access is then granted through IAM in this account only
  #checkov:skip=CKV_AWS_111:AWS default key policy; access is then granted through IAM in this account only
  statement {
    sid       = "AccountAdministersKeyThroughIam"
    actions   = ["kms:*"]
    resources = ["*"]

    principals {
      type        = "AWS"
      identifiers = ["arn:${local.partition}:iam::${local.account}:root"]
    }
  }

  statement {
    sid       = "TrailEncryptsItsLogs"
    actions   = ["kms:GenerateDataKey*"]
    resources = ["*"]

    principals {
      type        = "Service"
      identifiers = ["cloudtrail.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceArn"
      values   = [local.trail_arn]
    }

    condition {
      test     = "StringLike"
      variable = "kms:EncryptionContext:aws:cloudtrail:arn"
      values   = ["arn:${local.partition}:cloudtrail:*:${local.account}:trail/*"]
    }
  }

  statement {
    sid       = "TrailChecksTheKey"
    actions   = ["kms:DescribeKey"]
    resources = ["*"]

    principals {
      type        = "Service"
      identifiers = ["cloudtrail.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceArn"
      values   = [local.trail_arn]
    }
  }
}

resource "aws_kms_key" "audit" {
  description             = "Encrypts the audit logs of ${var.project}"
  enable_key_rotation     = true
  deletion_window_in_days = 30
  policy                  = data.aws_iam_policy_document.audit_key.json

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_kms_alias" "audit" {
  name          = "alias/${var.project}-audit"
  target_key_id = aws_kms_key.audit.key_id
}

# ---------------------------------------------------------------- bucket

resource "aws_s3_bucket" "audit" {
  #checkov:skip=CKV_AWS_144:cross-Region replication is not available in the new AWS experience (one Region per project)
  #checkov:skip=CKV_AWS_18:this is the log bucket; every change of its settings is traced by the trail
  #checkov:skip=CKV2_AWS_62:nothing consumes the logs automatically
  #checkov:skip=CKV_AWS_145:the trail encrypts each log file with the KMS key; AES256 only covers what it does not encrypt itself
  bucket = local.bucket

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_s3_bucket_ownership_controls" "audit" {
  bucket = aws_s3_bucket.audit.id

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_public_access_block" "audit" {
  bucket = aws_s3_bucket.audit.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# a deleted or overwritten log file can be recovered
resource "aws_s3_bucket_versioning" "audit" {
  bucket = aws_s3_bucket.audit.id

  versioning_configuration {
    status = "Enabled"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "audit" {
  bucket = aws_s3_bucket.audit.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_lifecycle_configuration" "audit" {
  bucket = aws_s3_bucket.audit.id

  rule {
    id     = "expire-old-logs"
    status = "Enabled"

    filter {}

    expiration {
      days = var.audit_retention_days
    }

    noncurrent_version_expiration {
      noncurrent_days = 30
    }

    abort_incomplete_multipart_upload {
      days_after_initiation = 7
    }
  }

  depends_on = [aws_s3_bucket_versioning.audit]
}

data "aws_iam_policy_document" "audit_bucket" {
  statement {
    sid       = "TrailReadsTheBucketAcl"
    actions   = ["s3:GetBucketAcl"]
    resources = [local.bucket_arn]

    principals {
      type        = "Service"
      identifiers = ["cloudtrail.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceArn"
      values   = [local.trail_arn]
    }
  }

  statement {
    sid       = "TrailWritesItsLogs"
    actions   = ["s3:PutObject"]
    resources = ["${local.bucket_arn}/AWSLogs/${local.account}/*"]

    principals {
      type        = "Service"
      identifiers = ["cloudtrail.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "s3:x-amz-acl"
      values   = ["bucket-owner-full-control"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceArn"
      values   = [local.trail_arn]
    }
  }

  statement {
    sid       = "DenyInsecureTransport"
    effect    = "Deny"
    actions   = ["s3:*"]
    resources = [local.bucket_arn, "${local.bucket_arn}/*"]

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

resource "aws_s3_bucket_policy" "audit" {
  bucket = aws_s3_bucket.audit.id
  policy = data.aws_iam_policy_document.audit_bucket.json

  # the public access block must exist first, or AWS may reject the policy call
  depends_on = [aws_s3_bucket_public_access_block.audit]
}

# ---------------------------------------------------------------- trail

resource "aws_cloudtrail" "audit" {
  #checkov:skip=CKV_AWS_252:no SNS topic: nobody reads a message per log file
  #checkov:skip=CKV2_AWS_10:no copy to CloudWatch Logs, billed per GB; the logs are read from the bucket
  name           = local.trail_name
  s3_bucket_name = aws_s3_bucket.audit.id
  kms_key_id     = aws_kms_key.audit.arn

  # IAM and sign-in events are recorded in us-east-1, not in the Region of the project
  is_multi_region_trail         = true
  include_global_service_events = true
  enable_log_file_validation    = true

  # first copy of the management events: free
  advanced_event_selector {
    name = "Every management event"

    field_selector {
      field  = "eventCategory"
      equals = ["Management"]
    }
  }

  # Object events are billed (0.10 USD per 100,000), so only where they matter: the Terraform state holds
  # sensitive values. Never the audit bucket itself: each log file written would create a new event.
  advanced_event_selector {
    name = "Objects of the Terraform state bucket"

    field_selector {
      field  = "eventCategory"
      equals = ["Data"]
    }

    field_selector {
      field  = "resources.type"
      equals = ["AWS::S3::Object"]
    }

    field_selector {
      field       = "resources.ARN"
      starts_with = ["${local.state_bucket_arn}/"]
    }
  }

  # AWS checks that the trail can write when it is created
  depends_on = [aws_s3_bucket_policy.audit]
}
