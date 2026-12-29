# A2-3 (CYBER-584), story CLOUD-US1 (CYBER-623): a VPC where only the load balancers face the Internet.
#
# Subnets, per availability zone:
#   public   /24  load balancers and the NAT gateway (tag kubernetes.io/role/elb)
#   private  /20  EKS nodes and pods: the VPC CNI gives each pod a VPC address (tag internal-elb)
#   database /24  RDS only: no route to the Internet, not even through the NAT
#
# One NAT gateway for the whole VPC, to limit the cost: if its zone fails, the private subnets lose
# their Internet access. Known limit, to state in the report (no network high availability).

data "aws_availability_zones" "available" {
  #checkov:skip=CKV_AWS_394:slice() below keeps exactly var.az_count zones, the first ones in name order
  state = "available"
}

locals {
  azs = slice(data.aws_availability_zones.available.names, 0, var.az_count)

  # 10.0.0.0/16 gives: public 10.0.0.0/24, 10.0.1.0/24 ; database 10.0.10.0/24, 10.0.11.0/24 ;
  # private 10.0.16.0/20, 10.0.32.0/20 (4096 addresses each, for the pods)
  public_subnets   = [for i in range(var.az_count) : cidrsubnet(var.vpc_cidr, 8, i)]
  database_subnets = [for i in range(var.az_count) : cidrsubnet(var.vpc_cidr, 8, 10 + i)]
  private_subnets  = [for i in range(var.az_count) : cidrsubnet(var.vpc_cidr, 4, 1 + i)]
}

module "vpc" {
  #checkov:skip=CKV_TF_1:public registry module pinned to an exact version (no git source to pin by commit)
  source  = "terraform-aws-modules/vpc/aws"
  version = "6.9.0"

  name = var.project
  cidr = var.vpc_cidr
  azs  = local.azs

  public_subnets   = local.public_subnets
  private_subnets  = local.private_subnets
  database_subnets = local.database_subnets

  enable_dns_hostnames = true
  enable_dns_support   = true

  # Internet access for the private subnets: one NAT gateway (cost), none for the database subnets
  enable_nat_gateway     = true
  single_nat_gateway     = true
  one_nat_gateway_per_az = false

  create_database_subnet_group           = true
  database_subnet_group_name             = var.project
  create_database_subnet_route_table     = true
  create_database_internet_gateway_route = false
  create_database_nat_gateway_route      = false

  # nothing gets a public IP unless it asks for one (the load balancers do)
  map_public_ip_on_launch = false

  # the default security group of the VPC allows nothing
  manage_default_security_group  = true
  default_security_group_ingress = []
  default_security_group_egress  = []

  # discovery tags of the AWS Load Balancer Controller
  public_subnet_tags = {
    "kubernetes.io/role/elb" = "1"
  }
  private_subnet_tags = {
    "kubernetes.io/role/internal-elb" = "1"
  }

  enable_flow_log                                 = var.enable_flow_logs
  create_flow_log_cloudwatch_log_group            = var.enable_flow_logs
  create_flow_log_cloudwatch_iam_role             = var.enable_flow_logs
  flow_log_cloudwatch_log_group_retention_in_days = var.flow_logs_retention_days
  flow_log_max_aggregation_interval               = 600
}

# Free gateway endpoint: traffic to S3 (ECR image layers, Terraform state) stays off the NAT gateway,
# which bills every GB it carries.
resource "aws_vpc_endpoint" "s3" {
  vpc_id            = module.vpc.vpc_id
  service_name      = "com.amazonaws.${var.region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = concat(module.vpc.private_route_table_ids, module.vpc.database_route_table_ids)

  tags = {
    Name = "${var.project}-s3"
  }
}

# Security group of the public load balancer, the only one open to the Internet (80 and 443).
# The edge root creates the load balancer and opens the pods to it.
resource "aws_security_group" "alb" {
  #checkov:skip=CKV2_AWS_5:attached to the load balancer of the edge root
  name        = "${var.project}-alb"
  description = "Public load balancer: HTTP and HTTPS from the Internet"
  vpc_id      = module.vpc.vpc_id

  tags = {
    Name = "${var.project}-alb"
  }
}

resource "aws_vpc_security_group_ingress_rule" "alb_http" {
  #checkov:skip=CKV_AWS_260:public load balancer: port 80 only redirects to HTTPS (CLOUD-US1)
  security_group_id = aws_security_group.alb.id
  description       = "HTTP from the Internet, redirected to HTTPS"
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 80
  to_port           = 80
}

resource "aws_vpc_security_group_ingress_rule" "alb_https" {
  security_group_id = aws_security_group.alb.id
  description       = "HTTPS from the Internet"
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

# to the pods (target type ip) and the nodes, inside the VPC only
resource "aws_vpc_security_group_egress_rule" "alb_to_vpc" {
  security_group_id = aws_security_group.alb.id
  description       = "To the targets inside the VPC"
  cidr_ipv4         = var.vpc_cidr
  ip_protocol       = "tcp"
  from_port         = 0
  to_port           = 65535
}
