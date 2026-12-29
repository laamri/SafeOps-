# Private registry (A2-5): one repository per image, a pushed tag can never be replaced.
# Permanent, like the rest of bootstrap: the image tags written in Git by the GitOps pull requests must still
# point to an image after a session is destroyed, and the CI can push outside a session.

data "aws_iam_policy_document" "images_key" {
  # checkov:skip=CKV_AWS_109: AWS default key policy, access is then granted through IAM
  # checkov:skip=CKV_AWS_111: AWS default key policy, access is then granted through IAM
  # checkov:skip=CKV_AWS_356: in a key policy, "*" means this key only
  statement {
    sid       = "AccountAdministersKeyThroughIam"
    actions   = ["kms:*"]
    resources = ["*"]

    principals {
      type        = "AWS"
      identifiers = ["arn:${data.aws_partition.current.partition}:iam::${data.aws_caller_identity.current.account_id}:root"]
    }
  }
}

resource "aws_kms_key" "images" {
  description             = "Encrypts the ${var.project} images in ECR"
  enable_key_rotation     = true
  deletion_window_in_days = 30
  policy                  = data.aws_iam_policy_document.images_key.json

  depends_on = [aws_budgets_budget.monthly]

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_kms_alias" "images" {
  name          = "alias/${var.project}-images"
  target_key_id = aws_kms_key.images.key_id
}

resource "aws_ecr_repository" "image" {
  for_each = var.image_repositories

  name                 = "${var.project}/${each.key}"
  image_tag_mutability = "IMMUTABLE"
  force_delete         = false # a repository that still holds images is never deleted

  image_scanning_configuration {
    scan_on_push = true
  }

  encryption_configuration {
    encryption_type = "KMS"
    kms_key         = aws_kms_key.images.arn
  }

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_ecr_lifecycle_policy" "image" {
  for_each = aws_ecr_repository.image

  repository = each.value.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "Keep the last 20 images; the tags of the overlay are among the most recent"
      selection = {
        tagStatus   = "any"
        countType   = "imageCountMoreThan"
        countNumber = 20
      }
      action = { type = "expire" }
    }]
  })
}
