output "state_bucket" {
  description = "S3 bucket holding the Terraform state of every root"
  value       = aws_s3_bucket.tfstate.bucket
}

output "state_kms_key_arn" {
  description = "KMS key that encrypts the state"
  value       = aws_kms_key.tfstate.arn
}

output "backend_hcl" {
  description = "Content of infra/terraform/backend.hcl, shared by the other roots (-backend-config)"
  value       = <<-EOT
    bucket       = "${aws_s3_bucket.tfstate.bucket}"
    region       = "${var.region}"
    encrypt      = true
    kms_key_id   = "${aws_kms_key.tfstate.arn}"
    use_lockfile = true
  EOT
}

output "budget_name" {
  description = "Name of the monthly budget (Billing and Cost Management > Budgets)"
  value       = aws_budgets_budget.monthly.name
}

output "domain_name_servers" {
  description = "The 4 name servers to enter at the registrar (custom DNS); empty without domain_name"
  value       = try(aws_route53_zone.main[0].name_servers, [])
}

output "image_repository_urls" {
  description = "URL of each ECR repository, where the CI pushes the images"
  value       = { for name, repository in aws_ecr_repository.image : name => repository.repository_url }
}
