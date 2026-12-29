# IAM role of the one-time Kubernetes job that creates the databases (infra/gitops/platform/db-setup).
# EKS Pod Identity: no OIDC provider to create in the account.

locals {
  setup_job_name = "db-setup" # namespace and service account of the job
}

data "aws_iam_policy_document" "setup_job_trust" {
  statement {
    actions = ["sts:AssumeRole", "sts:TagSession"]

    principals {
      type        = "Service"
      identifiers = ["pods.eks.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [data.aws_caller_identity.current.account_id]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/eks-cluster-name"
      values   = [coalesce(var.eks_cluster_name, var.project)]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/kubernetes-namespace"
      values   = [local.setup_job_name]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/kubernetes-service-account"
      values   = [local.setup_job_name]
    }
  }
}

data "aws_iam_policy_document" "setup_job" {
  statement {
    sid       = "FindTheDatabase"
    actions   = ["rds:DescribeDBInstances"]
    resources = [aws_db_instance.postgres.arn]
  }

  statement {
    sid     = "ReadPasswords"
    actions = ["secretsmanager:GetSecretValue"]
    resources = concat(
      [aws_db_instance.postgres.master_user_secret[0].secret_arn],
      [for key in keys(var.databases) : data.terraform_remote_state.secrets.outputs.database_secret_arns[key]],
    )
  }

  statement {
    sid       = "WriteServicePasswords"
    actions   = ["secretsmanager:PutSecretValue"]
    resources = [for key in keys(var.databases) : data.terraform_remote_state.secrets.outputs.database_secret_arns[key]]
  }

  statement {
    sid       = "DistinguishEmptyFromMalformedServiceSecrets"
    actions   = ["secretsmanager:DescribeSecret", "secretsmanager:ListSecretVersionIds"]
    resources = [for key in keys(var.databases) : data.terraform_remote_state.secrets.outputs.database_secret_arns[key]]
  }

  statement {
    sid       = "UseTheKeyThroughSecretsManager"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey"]
    resources = [data.terraform_remote_state.secrets.outputs.kms_key_arn]

    condition {
      test     = "StringEquals"
      variable = "kms:ViaService"
      values   = ["secretsmanager.${var.region}.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "kms:EncryptionContext:SecretARN"
      values = concat(
        [aws_db_instance.postgres.master_user_secret[0].secret_arn],
        [for key in keys(var.databases) : data.terraform_remote_state.secrets.outputs.database_secret_arns[key]],
      )
    }
  }
}

resource "aws_iam_role" "setup_job" {
  name               = "${var.project}-db-setup"
  description        = "Job that creates the databases and their limited users"
  assume_role_policy = data.aws_iam_policy_document.setup_job_trust.json
}

resource "aws_iam_role_policy" "setup_job" {
  name   = "database-setup"
  role   = aws_iam_role.setup_job.id
  policy = data.aws_iam_policy_document.setup_job.json
}

resource "aws_eks_pod_identity_association" "setup_job" {
  count = var.eks_cluster_name == null ? 0 : 1

  cluster_name    = var.eks_cluster_name
  namespace       = local.setup_job_name
  service_account = local.setup_job_name
  role_arn        = aws_iam_role.setup_job.arn
}
