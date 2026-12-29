# Public entrance of the platform (CYBER-623): DNS -> load balancer with HTTPS and WAF -> pods.
# The load balancer belongs to Terraform, not to a Kubernetes Ingress: nothing can be exposed without HTTPS and
# the WAF, and `terraform destroy` always removes it. Kubernetes only registers the pods (controller.tf).

data "aws_caller_identity" "current" {}

data "terraform_remote_state" "network" {
  backend = "s3"
  config = {
    bucket = "${var.project}-tfstate-${data.aws_caller_identity.current.account_id}"
    key    = "network/terraform.tfstate"
    region = var.region
  }
}

data "terraform_remote_state" "platform" {
  backend = "s3"
  config = {
    bucket = "${var.project}-tfstate-${data.aws_caller_identity.current.account_id}"
    key    = "platform/terraform.tfstate"
    region = var.region
  }
}

# created by bootstrap
data "aws_route53_zone" "main" {
  name = var.domain_name
}

data "aws_acm_certificate" "main" {
  domain   = var.domain_name
  statuses = ["ISSUED"]
}

locals {
  auth_host = "auth.${var.domain_name}"
  pod_port  = 8080 # frontend and Keycloak
}

# ---------------------------------------------------------------- load balancer

resource "aws_lb" "public" {
  # checkov:skip=CKV_AWS_150: destroyed after each session
  # checkov:skip=CKV2_AWS_76: same false positive as CKV_AWS_192 in waf.tf
  # checkov:skip=CKV_AWS_91: no bucket of access logs for a few hours; the WAF logs what it blocks
  name                       = "${var.project}-public"
  load_balancer_type         = "application"
  subnets                    = data.terraform_remote_state.network.outputs.public_subnet_ids
  security_groups            = [data.terraform_remote_state.network.outputs.alb_security_group_id]
  drop_invalid_header_fields = true
  idle_timeout               = 120
}

# Filled by the TargetGroupBindings of infra/gitops/apps/tiko/overlays/prod, which refer to these names
resource "aws_lb_target_group" "app" {
  # checkov:skip=CKV_AWS_378: HTTPS stops at the load balancer, the pods are only reachable inside the VPC
  for_each = toset(["frontend", "keycloak"])

  name                 = "${var.project}-${each.key}"
  vpc_id               = data.terraform_remote_state.network.outputs.vpc_id
  target_type          = "ip"
  protocol             = "HTTP"
  port                 = local.pod_port
  deregistration_delay = 30

  health_check {
    path     = "/"
    matcher  = "200-399"
    interval = 15
    timeout  = 5
  }
}

resource "aws_lb_listener" "http" {
  load_balancer_arn = aws_lb.public.arn
  port              = 80
  protocol          = "HTTP"

  default_action {
    type = "redirect"
    redirect {
      protocol    = "HTTPS"
      port        = "443"
      status_code = "HTTP_301"
    }
  }
}

resource "aws_lb_listener" "https" {
  load_balancer_arn = aws_lb.public.arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = data.aws_acm_certificate.main.arn

  # requests to the bare IP address or to another name
  default_action {
    type = "fixed-response"
    fixed_response {
      content_type = "text/plain"
      status_code  = "404"
    }
  }
}

resource "aws_lb_listener_rule" "keycloak" {
  listener_arn = aws_lb_listener.https.arn
  priority     = 10

  condition {
    host_header { values = [local.auth_host] }
  }
  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.app["keycloak"].arn
  }
}

resource "aws_lb_listener_rule" "frontend" {
  listener_arn = aws_lb_listener.https.arn
  priority     = 20

  condition {
    host_header { values = [var.domain_name, "*.${var.domain_name}"] }
  }
  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.app["frontend"].arn
  }
}

# The pods use the security group of the nodes
resource "aws_vpc_security_group_ingress_rule" "pods_from_alb" {
  security_group_id            = data.terraform_remote_state.platform.outputs.node_security_group_id
  description                  = "Frontend and Keycloak, from the public load balancer"
  referenced_security_group_id = data.terraform_remote_state.network.outputs.alb_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = local.pod_port
  to_port                      = local.pod_port
}

# ---------------------------------------------------------------- DNS

# portal, then auth.<domain> and every organization
resource "aws_route53_record" "public" {
  for_each = toset([var.domain_name, "*.${var.domain_name}"])

  zone_id = data.aws_route53_zone.main.zone_id
  name    = each.key
  type    = "A"

  alias {
    name                   = aws_lb.public.dns_name
    zone_id                = aws_lb.public.zone_id
    evaluate_target_health = false
  }
}
