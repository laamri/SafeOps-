data "aws_caller_identity" "current" {}

data "aws_partition" "current" {}

# VPC and subnets, from the state of the network root
data "terraform_remote_state" "network" {
  backend = "s3"
  config = {
    bucket = "${var.project}-tfstate-${data.aws_caller_identity.current.account_id}"
    key    = "network/terraform.tfstate"
    region = var.region
  }
}

# The volumes of the pods (RabbitMQ) are created by the EBS driver, which leaves them in clear unless told
# otherwise: encrypt every new volume of the Region.
resource "aws_ebs_encryption_by_default" "this" {
  enabled = true
}

module "eks" {
  # checkov:skip=CKV_TF_1: registry module pinned to an exact version
  source  = "terraform-aws-modules/eks/aws"
  version = "21.30.2"

  name               = var.project
  kubernetes_version = var.kubernetes_version

  # never roll over to extended support, billed several times more per hour
  upgrade_policy = { support_type = "STANDARD" }

  vpc_id     = data.terraform_remote_state.network.outputs.vpc_id
  subnet_ids = data.terraform_remote_state.network.outputs.private_subnet_ids

  # kubectl from the team's addresses, nodes through the VPC
  endpoint_private_access      = true
  endpoint_public_access       = true
  endpoint_public_access_cidrs = var.api_allowed_cidrs

  # the identity that runs `terraform apply` administers the cluster
  enable_cluster_creator_admin_permissions = true

  enabled_log_types                      = ["api", "audit", "authenticator"]
  cloudwatch_log_group_retention_in_days = 7

  # Kubernetes secrets encrypted with a KMS key of the account
  create_kms_key                  = true
  enable_kms_key_rotation         = true
  kms_key_deletion_window_in_days = 7
  encryption_config               = { resources = ["secrets"] }

  enable_irsa = var.enable_irsa

  addons = {
    vpc-cni = {
      before_compute = true
      # without this the NetworkPolicies of the applications are accepted but not applied
      configuration_values = jsonencode({ enableNetworkPolicy = "true" })
    }
    eks-pod-identity-agent = { before_compute = true }
    kube-proxy             = {}
    coredns                = {}
    aws-ebs-csi-driver = {
      # EKS has no default StorageClass: without it the RabbitMQ volume stays pending
      configuration_values = jsonencode({ defaultStorageClass = { enabled = true } })
      pod_identity_association = [{
        role_arn        = aws_iam_role.ebs_csi.arn
        service_account = "ebs-csi-controller-sa"
      }]
    }
  }

  eks_managed_node_groups = {
    default = {
      ami_type       = "AL2023_x86_64_STANDARD"
      instance_types = var.node_instance_types
      capacity_type  = "ON_DEMAND"

      min_size     = var.node_count
      desired_size = var.node_count
      max_size     = var.node_count + 1 # one more during a node update

      block_device_mappings = {
        root = {
          device_name = "/dev/xvda"
          ebs = {
            volume_type           = "gp3"
            volume_size           = 30
            encrypted             = true
            delete_on_termination = true
          }
        }
      }
    }
  }
}

# ---------------------------------------------------------------- role of the EBS driver (EKS Pod Identity)

data "aws_iam_policy_document" "pod_identity_trust" {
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
  }
}

resource "aws_iam_role" "ebs_csi" {
  name               = "${var.project}-ebs-csi"
  description        = "EBS CSI driver: creates and attaches the volumes of the pods"
  assume_role_policy = data.aws_iam_policy_document.pod_identity_trust.json
}

resource "aws_iam_role_policy_attachment" "ebs_csi" {
  role       = aws_iam_role.ebs_csi.name
  policy_arn = "arn:${data.aws_partition.current.partition}:iam::aws:policy/service-role/AmazonEBSCSIDriverPolicy"
}
