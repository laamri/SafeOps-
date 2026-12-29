output "portal_url" {
  description = "Public address of the portal"
  value       = "https://${var.domain_name}"
}

output "load_balancer_dns_name" {
  description = "AWS name of the public load balancer, behind the DNS records"
  value       = aws_lb.public.dns_name
}
