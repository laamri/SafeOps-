# No AWS access: the providers and the other states are mocked. Run with `terraform test`.

mock_provider "aws" {
  mock_data "aws_caller_identity" { defaults = { account_id = "111122223333" } }
  mock_data "aws_iam_policy_document" { defaults = { json = "{}" } }
  mock_data "aws_eks_cluster" {
    defaults = { endpoint = "https://cluster.invalid", certificate_authority = [{ data = "dGVzdA==" }] }
  }
  mock_data "aws_acm_certificate" { defaults = { arn = "arn:aws:acm:eu-north-1:111122223333:certificate/issued" } }

  # the provider checks the format of these addresses
  mock_resource "aws_lb" { defaults = { arn = "arn:aws:elasticloadbalancing:eu-north-1:111122223333:loadbalancer/app/tiko-public/1" } }
  mock_resource "aws_lb_listener" { defaults = { arn = "arn:aws:elasticloadbalancing:eu-north-1:111122223333:listener/app/tiko-public/1/1" } }
  mock_resource "aws_lb_target_group" { defaults = { arn = "arn:aws:elasticloadbalancing:eu-north-1:111122223333:targetgroup/tiko/1" } }
  mock_resource "aws_wafv2_web_acl" { defaults = { arn = "arn:aws:wafv2:eu-north-1:111122223333:regional/webacl/tiko-public/1" } }
  mock_resource "aws_cloudwatch_log_group" { defaults = { arn = "arn:aws:logs:eu-north-1:111122223333:log-group:aws-waf-logs-tiko" } }
  mock_resource "aws_iam_role" { defaults = { arn = "arn:aws:iam::111122223333:role/tiko-load-balancer-controller" } }
}

mock_provider "helm" {}

override_data {
  target = data.terraform_remote_state.network
  values = { outputs = { vpc_id = "vpc-1", public_subnet_ids = ["subnet-1", "subnet-2"], alb_security_group_id = "sg-alb" } }
}

override_data {
  target = data.terraform_remote_state.platform
  values = { outputs = { cluster_name = "tiko", node_security_group_id = "sg-nodes" } }
}

variables {
  domain_name = "example.com"
}

run "everything_goes_through_https" {
  assert {
    condition     = aws_lb_listener.http.default_action[0].type == "redirect" && aws_lb_listener.http.default_action[0].redirect[0].protocol == "HTTPS"
    error_message = "port 80 must only redirect to HTTPS"
  }
  assert {
    condition     = aws_lb_listener.https.certificate_arn == data.aws_acm_certificate.main.arn && aws_lb_listener.https.default_action[0].type == "fixed-response"
    error_message = "port 443 uses the certificate of the domain and answers 404 to an unknown name"
  }
  assert {
    condition     = toset(keys(aws_route53_record.public)) == toset(["example.com", "*.example.com"])
    error_message = "the portal, auth.<domain> and <organization>.<domain> must reach the load balancer"
  }
}

run "auth_goes_to_keycloak_before_the_wildcard" {
  assert {
    condition     = one(one(aws_lb_listener_rule.keycloak.condition).host_header).values == toset(["auth.example.com"]) && aws_lb_listener_rule.keycloak.priority < aws_lb_listener_rule.frontend.priority
    error_message = "auth.<domain> also matches *.<domain>: its rule must come first"
  }
}

run "the_firewall_is_in_front" {
  assert {
    condition     = aws_wafv2_web_acl_association.public.resource_arn == aws_lb.public.arn
    error_message = "the WAF must be attached to the public load balancer"
  }
  assert {
    condition = toset([for r in aws_wafv2_web_acl.public.rule : r.name]) == toset([
      "keycloak-admin", "rate-limit", "AWSManagedRulesAmazonIpReputationList", "AWSManagedRulesCommonRuleSet",
      "AWSManagedRulesKnownBadInputsRuleSet", "AWSManagedRulesSQLiRuleSet",
    ])
    error_message = "a rule of the firewall is missing"
  }
  assert {
    condition     = alltrue([for r in aws_wafv2_web_acl.public.rule : length(r.action) == 1 ? length(r.action[0].block) == 1 : length(r.override_action[0].none) == 1])
    error_message = "every rule must block, not only count"
  }
}

run "the_admin_console_of_keycloak_is_not_public" {
  assert {
    condition = alltrue([
      for path in ["/admin/", "/admin/realms/tiko/users", "/realms/master/protocol/openid-connect/auth", "/realms/tiko-other/", "/metrics"] :
      !anytrue([for allowed in local.keycloak_public_paths : startswith(path, allowed)])
    ])
    error_message = "an administration path of Keycloak is allowed"
  }
  assert {
    condition = alltrue([
      for path in ["/realms/tiko/protocol/openid-connect/auth", "/realms/tiko/login-actions/authenticate", "/resources/x/login/keycloak.v2/css/styles.css"] :
      anytrue([for allowed in local.keycloak_public_paths : startswith(path, allowed)])
    ])
    error_message = "a path of the sign-in page is refused"
  }
}

run "the_controller_only_registers_pods" {
  assert {
    condition = alltrue([
      for s in data.aws_iam_policy_document.controller.statement :
      alltrue([for a in s.actions : !can(regex("\\*|Create|Delete|Authorize|Revoke", a))]) &&
      (toset(s.resources) == toset(["*"]) ? alltrue([for a in s.actions : can(regex(":Describe", a))]) : toset(s.resources) == toset([for g in aws_lb_target_group.app : g.arn]))
    ])
    error_message = "the controller may read, and change the two target groups of the project, nothing else"
  }
  assert {
    condition     = yamldecode(helm_release.controller.values[0]).createIngressClassResource == false
    error_message = "an Ingress must not create a second load balancer, without the WAF"
  }
}
