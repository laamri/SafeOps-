# DNS zone and certificate (CYBER-623), sending domain (CYBER-634). No AWS access, everything is mocked. Run with `terraform test`.

mock_provider "aws" {
  mock_data "aws_caller_identity" { defaults = { account_id = "111122223333" } }
  mock_data "aws_partition" { defaults = { partition = "aws" } }
  mock_data "aws_iam_policy_document" { defaults = { json = "{}" } }
  mock_resource "aws_iam_policy" { defaults = { arn = "arn:aws:iam::111122223333:policy/tiko-ecr-push" } }
  mock_resource "aws_acm_certificate" {
    defaults = {
      domain_validation_options = [
        { domain_name = "example.com", resource_record_name = "_a.example.com.", resource_record_type = "CNAME", resource_record_value = "_b.acm-validations.aws." },
        { domain_name = "*.example.com", resource_record_name = "_a.example.com.", resource_record_type = "CNAME", resource_record_value = "_b.acm-validations.aws." },
      ]
    }
  }
  mock_resource "aws_sesv2_email_identity" {
    defaults = { dkim_signing_attributes = { tokens = ["t1", "t2", "t3"] } }
  }
}

variables {
  budget_alert_emails = ["team@example.com"]
}

run "no_domain_no_dns" {
  command = plan
  variables { domain_name = "" }
  assert {
    condition     = length(aws_route53_zone.main) + length(aws_acm_certificate.main) + length(aws_route53_record.certificate_validation) + length(aws_sesv2_email_identity.main) + length(aws_route53_record.ses_dkim) + length(aws_route53_record.dmarc) == 0
    error_message = "nothing about the domain must be created before it is bought"
  }
}

run "certificate_covers_every_subdomain" {
  variables { domain_name = "example.com" }
  assert {
    condition     = aws_acm_certificate.main[0].subject_alternative_names == toset(["*.example.com"])
    error_message = "auth.<domain> and <organization>.<domain> need the wildcard"
  }
  assert {
    condition     = aws_route53_record.certificate_validation[0].name == "_a.example.com." && aws_route53_record.certificate_validation[0].type == "CNAME"
    error_message = "the validation record of the certificate is wrong"
  }
}

run "ses_signs_with_the_domain" {
  variables { domain_name = "example.com" }
  assert {
    condition     = aws_sesv2_email_identity.main[0].email_identity == "example.com"
    error_message = "SES must send for the domain of the platform"
  }
  assert {
    condition = { for r in aws_route53_record.ses_dkim : r.name => one(r.records) } == {
      "t1._domainkey.example.com" = "t1.dkim.amazonses.com"
      "t2._domainkey.example.com" = "t2.dkim.amazonses.com"
      "t3._domainkey.example.com" = "t3.dkim.amazonses.com"
    }
    error_message = "the 3 DKIM records are wrong: SES would never verify the domain"
  }
  assert {
    condition     = aws_route53_record.dmarc[0].name == "_dmarc.example.com" && aws_route53_record.dmarc[0].type == "TXT" && one(aws_route53_record.dmarc[0].records) == "v=DMARC1; p=none"
    error_message = "the DMARC record is wrong: receivers would not know the policy of the domain"
  }
}
