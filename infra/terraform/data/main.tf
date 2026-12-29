data "aws_caller_identity" "current" {}

data "aws_partition" "current" {}

# VPC and database subnets, from the state of the network root
data "terraform_remote_state" "network" {
  backend = "s3"
  config = {
    bucket = "${var.project}-tfstate-${data.aws_caller_identity.current.account_id}"
    key    = "network/terraform.tfstate"
    region = var.region
  }
}

# The independent secrets root survives this RDS stack and the EKS cluster.
data "terraform_remote_state" "secrets" {
  backend = "s3"
  config = {
    bucket = "${var.project}-tfstate-${data.aws_caller_identity.current.account_id}"
    key    = "secrets/terraform.tfstate"
    region = var.region
  }
}

# ---------------------------------------------------------------- database

resource "aws_security_group" "database" {
  name        = "${var.project}-database"
  description = "RDS PostgreSQL: port 5432 from the EKS nodes only"
  vpc_id      = data.terraform_remote_state.network.outputs.vpc_id

  tags = { Name = "${var.project}-database" }
}

resource "aws_vpc_security_group_ingress_rule" "postgres_from_nodes" {
  count = var.eks_node_security_group_id == null ? 0 : 1

  security_group_id            = aws_security_group.database.id
  description                  = "PostgreSQL from the EKS nodes"
  referenced_security_group_id = var.eks_node_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

resource "aws_db_parameter_group" "postgres" {
  name_prefix = "${var.project}-postgres17-"
  family      = "postgres17"
  description = "Refuses connections without TLS"

  parameter {
    name  = "rds.force_ssl"
    value = "1"
  }

  # Preserve error events but omit SQL/bind text that can contain ALTER ROLE passwords.
  # Reviewed tradeoff: less query-text diagnostics, no change to persistent resources.
  dynamic "parameter" {
    for_each = {
      log_statement                     = "none"
      log_min_duration_statement        = "-1"
      log_min_duration_sample           = "-1"
      log_statement_sample_rate         = "0"
      log_min_error_statement           = "panic"
      log_parameter_max_length          = "0"
      log_parameter_max_length_on_error = "0"
      log_error_verbosity               = "terse"
    }
    content {
      name  = parameter.key
      value = parameter.value
    }
  }

  lifecycle {
    create_before_destroy = true
  }
}

resource "aws_db_instance" "postgres" {
  # checkov:skip=CKV_AWS_157: single-AZ is the choice of CYBER-625, to control cost
  # checkov:skip=CKV_AWS_293: the environment is destroyed after each session (CYBER-624)
  # checkov:skip=CKV_AWS_161: services log in with their own password (CYBER-625), IAM login is not used
  # checkov:skip=CKV_AWS_118: enhanced monitoring is billed through CloudWatch Logs and not needed for a demo
  # checkov:skip=CKV_AWS_129: log export is billed through CloudWatch Logs and not needed for a demo
  # checkov:skip=CKV_AWS_353: performance insights are not needed for a demo
  # checkov:skip=CKV2_AWS_30: query logging could write personal data to the logs
  identifier     = var.project
  engine         = "postgres"
  engine_version = "17"
  instance_class = var.instance_class

  allocated_storage = 20
  storage_type      = "gp3"
  storage_encrypted = true
  kms_key_id        = data.terraform_remote_state.secrets.outputs.kms_key_arn

  # the master password is generated and stored in Secrets Manager by RDS: Terraform never sees it
  username                      = "${var.project}_admin"
  manage_master_user_password   = true
  master_user_secret_kms_key_id = data.terraform_remote_state.secrets.outputs.kms_key_id

  multi_az               = false
  publicly_accessible    = false
  db_subnet_group_name   = data.terraform_remote_state.network.outputs.database_subnet_group_name
  vpc_security_group_ids = [aws_security_group.database.id]
  parameter_group_name   = aws_db_parameter_group.postgres.name

  backup_retention_period    = var.backup_retention_days
  copy_tags_to_snapshot      = true
  auto_minor_version_upgrade = true
  apply_immediately          = true

  # nothing billed must remain after a destroy (CYBER-624): no final snapshot, backups deleted too
  deletion_protection      = false
  skip_final_snapshot      = true
  delete_automated_backups = true
}
