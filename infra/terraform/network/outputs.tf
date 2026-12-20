output "vpc_id" {
  description = "VPC of the environment"
  value       = module.vpc.vpc_id
}

output "vpc_cidr" {
  description = "Address range of the VPC"
  value       = module.vpc.vpc_cidr_block
}

output "azs" {
  description = "Availability zones used"
  value       = local.azs
}

output "public_subnet_ids" {
  description = "Public subnets: load balancers and NAT gateway"
  value       = module.vpc.public_subnets
}

output "private_subnet_ids" {
  description = "Private subnets: EKS nodes and pods"
  value       = module.vpc.private_subnets
}

output "database_subnet_ids" {
  description = "Database subnets: RDS only, no Internet route"
  value       = module.vpc.database_subnets
}

output "database_subnet_group_name" {
  description = "RDS subnet group over the database subnets"
  value       = module.vpc.database_subnet_group_name
}

output "alb_security_group_id" {
  description = "Security group of the public load balancer (edge root)"
  value       = aws_security_group.alb.id
}

output "nat_public_ips" {
  description = "Public address of the NAT gateway: outgoing traffic of the pods (Stripe, SMTP) comes from it"
  value       = module.vpc.nat_public_ips
}
