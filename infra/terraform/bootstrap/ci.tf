# Access of GitHub Actions to AWS (A2-4, CYBER-585): push images to the project's ECR repositories.
#
# The account has no "Identity providers" page, so there is no OIDC role: the CI uses an IAM user with an
# access key. The user and its key are created by hand and the key goes straight to the GitHub secrets, so
# it is never in the code nor in the state. Here in bootstrap because the key must survive `session.sh down`.

data "aws_iam_policy_document" "ecr_push" {
  # checkov:skip=CKV_AWS_356: ecr:GetAuthorizationToken accepts no resource
  statement {
    sid       = "LogInToEcr"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }

  statement {
    sid = "PushProjectImages"
    actions = [
      "ecr:BatchCheckLayerAvailability",
      "ecr:BatchGetImage",
      "ecr:CompleteLayerUpload",
      "ecr:InitiateLayerUpload",
      "ecr:PutImage",
      "ecr:UploadLayerPart",
    ]
    resources = [
      "arn:${data.aws_partition.current.partition}:ecr:${var.region}:${data.aws_caller_identity.current.account_id}:repository/${var.project}/*",
    ]
  }
}

resource "aws_iam_policy" "ecr_push" {
  name        = "${var.project}-ecr-push"
  description = "GitHub Actions: push images to the ${var.project} repositories"
  policy      = data.aws_iam_policy_document.ecr_push.json
}

resource "aws_iam_user_policy_attachment" "ci_ecr_push" {
  # checkov:skip=CKV_AWS_40: a single technical user, a group would add nothing
  count = var.ci_user_name == "" ? 0 : 1

  user       = var.ci_user_name
  policy_arn = aws_iam_policy.ecr_push.arn
}
