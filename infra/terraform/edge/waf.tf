# Web application firewall of the public load balancer. 1,125 capacity units for the AWS rules: under the 1,500
# included in the price.

locals {
  aws_rules = {
    AWSManagedRulesAmazonIpReputationList = { priority = 10, count_only = [] }
    AWSManagedRulesKnownBadInputsRuleSet  = { priority = 11, count_only = [] }
    AWSManagedRulesSQLiRuleSet            = { priority = 12, count_only = [] }
    # this rule refuses bodies over 8 KB, and the payment events of Stripe can be larger
    AWSManagedRulesCommonRuleSet = { priority = 13, count_only = ["SizeRestrictions_BODY"] }
  }

  # what a browser needs from Keycloak; the rest (admin console, admin API, master realm) is refused
  keycloak_public_paths = ["/realms/${var.keycloak_realm}/", "/resources/"]
}

resource "aws_wafv2_web_acl" "public" {
  # checkov:skip=CKV_AWS_192: AWSManagedRulesKnownBadInputsRuleSet is in local.aws_rules, which Checkov cannot read
  name        = "${var.project}-public"
  description = "Public load balancer of the ${var.project} platform"
  scope       = "REGIONAL"

  default_action {
    allow {}
  }

  rule {
    name     = "keycloak-admin"
    priority = 0

    action {
      block {}
    }

    statement {
      and_statement {
        # starts with, so that "auth.<domain>:443" does not get around the rule
        statement {
          byte_match_statement {
            search_string         = local.auth_host
            positional_constraint = "STARTS_WITH"
            field_to_match {
              single_header { name = "host" }
            }
            text_transformation {
              priority = 0
              type     = "LOWERCASE"
            }
          }
        }
        # the path is decoded first: /%61dmin and /resources/../admin are refused too
        dynamic "statement" {
          for_each = local.keycloak_public_paths
          content {
            not_statement {
              statement {
                byte_match_statement {
                  search_string         = statement.value
                  positional_constraint = "STARTS_WITH"
                  field_to_match {
                    uri_path {}
                  }
                  text_transformation {
                    priority = 0
                    type     = "URL_DECODE"
                  }
                  text_transformation {
                    priority = 1
                    type     = "NORMALIZE_PATH"
                  }
                }
              }
            }
          }
        }
      }
    }

    visibility_config {
      metric_name                = "keycloak-admin"
      cloudwatch_metrics_enabled = true
      sampled_requests_enabled   = true
    }
  }

  rule {
    name     = "rate-limit"
    priority = 1

    action {
      block {}
    }

    statement {
      rate_based_statement {
        limit                 = var.requests_per_5_minutes
        evaluation_window_sec = 300
        aggregate_key_type    = "IP"
      }
    }

    visibility_config {
      metric_name                = "rate-limit"
      cloudwatch_metrics_enabled = true
      sampled_requests_enabled   = true
    }
  }

  dynamic "rule" {
    for_each = local.aws_rules
    content {
      name     = rule.key
      priority = rule.value.priority

      override_action {
        none {}
      }

      statement {
        managed_rule_group_statement {
          vendor_name = "AWS"
          name        = rule.key

          dynamic "rule_action_override" {
            for_each = rule.value.count_only
            content {
              name = rule_action_override.value
              action_to_use {
                count {}
              }
            }
          }
        }
      }

      visibility_config {
        metric_name                = rule.key
        cloudwatch_metrics_enabled = true
        sampled_requests_enabled   = true
      }
    }
  }

  visibility_config {
    metric_name                = "${var.project}-public"
    cloudwatch_metrics_enabled = true
    sampled_requests_enabled   = true
  }
}

resource "aws_wafv2_web_acl_association" "public" {
  resource_arn = aws_lb.public.arn
  web_acl_arn  = aws_wafv2_web_acl.public.arn
}

# ---------------------------------------------------------------- logs of the blocked requests

resource "aws_cloudwatch_log_group" "waf" {
  # checkov:skip=CKV_AWS_158: encrypted by AWS; no secret inside, the sensitive headers are removed
  # checkov:skip=CKV_AWS_338: destroyed after each session
  name              = "aws-waf-logs-${var.project}" # this prefix is required by AWS
  retention_in_days = 7
}

resource "aws_wafv2_web_acl_logging_configuration" "public" {
  resource_arn            = aws_wafv2_web_acl.public.arn
  log_destination_configs = [aws_cloudwatch_log_group.waf.arn]

  dynamic "redacted_fields" {
    for_each = ["authorization", "cookie"]
    content {
      single_header { name = redacted_fields.value }
    }
  }

  logging_filter {
    default_behavior = "DROP"
    filter {
      behavior    = "KEEP"
      requirement = "MEETS_ANY"
      condition {
        action_condition { action = "BLOCK" }
      }
      condition {
        action_condition { action = "EXCLUDED_AS_COUNT" }
      }
    }
  }
}
