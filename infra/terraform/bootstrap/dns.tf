# Public DNS zone of the platform domain (CYBER-623). It lives here and not in the edge root because
# a recreated zone gets new name servers, which would break the delegation set at the registrar.
# The records of the application belong to the edge root.

resource "aws_route53_zone" "main" {
  # checkov:skip=CKV2_AWS_38: DNSSEC needs a KMS key in us-east-1, the project account has a single Region
  # checkov:skip=CKV2_AWS_39: query logs need a log group in us-east-1, the project account has a single Region
  count = var.domain_name == "" ? 0 : 1

  name    = var.domain_name
  comment = "Public zone of the ${var.project} platform"

  depends_on = [aws_budgets_budget.monthly]

  lifecycle {
    prevent_destroy = true
  }
}

# Public certificate of the portal and of every subdomain (organizations, auth). Free, and here for the same
# reason as the zone: validated once, instead of waiting for the DNS during each billed session.
# Terraform does not wait for the validation: AWS issues the certificate once the name servers of the zone are
# set at the registrar, within 72 hours, then renews it.
resource "aws_acm_certificate" "main" {
  count = var.domain_name == "" ? 0 : 1

  domain_name               = var.domain_name
  subject_alternative_names = ["*.${var.domain_name}"]
  validation_method         = "DNS"

  lifecycle {
    create_before_destroy = true
  }
}

# the domain and its wildcard share the same validation record
resource "aws_route53_record" "certificate_validation" {
  count = var.domain_name == "" ? 0 : 1

  zone_id = aws_route53_zone.main[0].zone_id
  name    = one([for o in aws_acm_certificate.main[0].domain_validation_options : o.resource_record_name if o.domain_name == var.domain_name])
  type    = one([for o in aws_acm_certificate.main[0].domain_validation_options : o.resource_record_type if o.domain_name == var.domain_name])
  records = [one([for o in aws_acm_certificate.main[0].domain_validation_options : o.resource_record_value if o.domain_name == var.domain_name])]
  ttl     = 300
}
