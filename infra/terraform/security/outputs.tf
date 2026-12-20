output "audit_trail" {
  description = "Name of the CloudTrail trail"
  value       = aws_cloudtrail.audit.name
}

output "audit_bucket" {
  description = "S3 bucket of the audit logs"
  value       = aws_s3_bucket.audit.bucket
}
