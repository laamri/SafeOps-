# Domain that sends the e-mails of the platform through Amazon SES, instead of Mailpit (CYBER-634). Here with the
# DNS zone because the proof of ownership must survive `session.sh down`.
# The SMTP user is created by hand in the SES console, so that its password is never in the state.

resource "aws_sesv2_email_identity" "main" {
  count = var.domain_name == "" ? 0 : 1

  email_identity = var.domain_name

  dkim_signing_attributes {
    next_signing_key_length = "RSA_2048_BIT"
  }

  depends_on = [aws_budgets_budget.monthly]
}

# DKIM: AWS signs every message, and these 3 records prove that the domain is ours. SES always gives 3 tokens.
resource "aws_route53_record" "ses_dkim" {
  count = var.domain_name == "" ? 0 : 3

  zone_id = aws_route53_zone.main[0].zone_id
  name    = "${aws_sesv2_email_identity.main[0].dkim_signing_attributes[0].tokens[count.index]}._domainkey.${var.domain_name}"
  type    = "CNAME"
  records = ["${aws_sesv2_email_identity.main[0].dkim_signing_attributes[0].tokens[count.index]}.dkim.amazonses.com"]
  ttl     = 300
}

# DMARC: tells the receiving servers what to do with a message that claims to come from the domain but is not
# signed by it. p=none first: nothing is refused while we check that every e-mail passes, then p=quarantine.
resource "aws_route53_record" "dmarc" {
  count = var.domain_name == "" ? 0 : 1

  zone_id = aws_route53_zone.main[0].zone_id
  name    = "_dmarc.${var.domain_name}"
  type    = "TXT"
  records = ["v=DMARC1; p=none"]
  ttl     = 300
}
