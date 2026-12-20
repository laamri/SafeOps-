# AWS Load Balancer Controller: adds the pods of the frontend and of Keycloak to the target groups, and removes
# them. It can neither create a load balancer nor open a security group.

locals {
  controller_name      = "aws-load-balancer-controller" # service account
  controller_namespace = "kube-system"
}

data "aws_iam_policy_document" "controller_trust" {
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

# Rights given by the documentation of the controller for existing target groups, limited to ours
data "aws_iam_policy_document" "controller" {
  # checkov:skip=CKV_AWS_356: the Describe actions accept no resource
  statement {
    sid = "Read"
    actions = [
      "ec2:DescribeInstances",
      "ec2:DescribeSecurityGroups",
      "ec2:DescribeVpcs",
      "elasticloadbalancing:DescribeTargetGroups",
      "elasticloadbalancing:DescribeTargetHealth",
    ]
    resources = ["*"]
  }

  statement {
    sid = "RegisterPods"
    actions = [
      "elasticloadbalancing:DeregisterTargets",
      "elasticloadbalancing:ModifyTargetGroup",
      "elasticloadbalancing:ModifyTargetGroupAttributes",
      "elasticloadbalancing:RegisterTargets",
    ]
    resources = [for group in aws_lb_target_group.app : group.arn]
  }
}

resource "aws_iam_role" "controller" {
  name               = "${var.project}-load-balancer-controller"
  description        = "AWS Load Balancer Controller: registers the pods in the target groups"
  assume_role_policy = data.aws_iam_policy_document.controller_trust.json
}

resource "aws_iam_role_policy" "controller" {
  name   = "target-groups"
  role   = aws_iam_role.controller.id
  policy = data.aws_iam_policy_document.controller.json
}

resource "aws_eks_pod_identity_association" "controller" {
  cluster_name    = data.aws_eks_cluster.main.name
  namespace       = local.controller_namespace
  service_account = local.controller_name
  role_arn        = aws_iam_role.controller.arn
}

resource "helm_release" "controller" {
  name       = local.controller_name
  namespace  = local.controller_namespace
  repository = "https://aws.github.io/eks-charts"
  chart      = "aws-load-balancer-controller"
  version    = "3.7.1"
  timeout    = 300

  values = [yamlencode({
    clusterName    = data.aws_eks_cluster.main.name
    region         = var.region
    vpcId          = data.terraform_remote_state.network.outputs.vpc_id
    serviceAccount = { name = local.controller_name }

    # target groups only: an Ingress or a Service of type LoadBalancer creates nothing
    createIngressClassResource  = false
    enableServiceMutatorWebhook = false
    enableShield                = false
    enableWaf                   = false
    enableWafv2                 = false
  })]

  # the pods get their AWS role when they start
  depends_on = [aws_eks_pod_identity_association.controller, aws_iam_role_policy.controller]
}
