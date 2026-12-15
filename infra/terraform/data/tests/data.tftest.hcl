# No AWS access: the provider and the network state are mocked. Run with `terraform test`.

mock_provider "aws" {
  mock_data "aws_caller_identity" { defaults = { account_id = "111122223333" } }
  mock_data "aws_partition" { defaults = { partition = "aws" } }
  mock_data "aws_iam_policy_document" { defaults = { json = "{}" } }
  mock_resource "aws_db_instance" {
    defaults = {
      arn                = "arn:aws:rds:eu-north-1:111122223333:db:tiko"
      master_user_secret = [{ secret_arn = "arn:aws:secretsmanager:eu-north-1:111122223333:secret:rds-master" }]
    }
  }
  mock_resource "aws_iam_role" { defaults = { arn = "arn:aws:iam::111122223333:role/tiko-db-setup" } }
  mock_resource "aws_kms_key" { defaults = { arn = "arn:aws:kms:eu-north-1:111122223333:key/11111111-2222-3333-4444-555555555555" } }
}

override_data {
  target = data.terraform_remote_state.network
  values = { outputs = { vpc_id = "vpc-1", database_subnet_group_name = "tiko" } }
}

override_data {
  target = data.terraform_remote_state.secrets
  values = { outputs = {
    kms_key_arn = "arn:aws:kms:eu-north-1:111122223333:key/11111111-2222-3333-4444-555555555555"
    kms_key_id  = "11111111-2222-3333-4444-555555555555"
    database_secret_names = {
      platform = "tiko/db/platform", queue = "tiko/db/queue", appointments = "tiko/db/appointments", keycloak = "tiko/db/keycloak"
    }
    database_secret_arns = {
      platform     = "arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/db/platform-123456"
      queue        = "arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/db/queue-123456"
      appointments = "arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/db/appointments-123456"
      keycloak     = "arn:aws:secretsmanager:eu-north-1:111122223333:secret:tiko/db/keycloak-123456"
    }
  } }
}

run "database_is_private_encrypted_and_backed_up" {
  assert {
    condition     = !aws_db_instance.postgres.publicly_accessible && aws_db_instance.postgres.storage_encrypted
    error_message = "the database must be private and encrypted"
  }
  assert {
    condition     = !aws_db_instance.postgres.multi_az && aws_db_instance.postgres.backup_retention_period >= 1
    error_message = "CYBER-625: single-AZ with backups"
  }
  assert {
    condition     = aws_db_instance.postgres.manage_master_user_password && aws_db_instance.postgres.password == null
    error_message = "the master password must stay out of the Terraform state"
  }
  assert {
    condition     = aws_db_instance.postgres.kms_key_id == data.terraform_remote_state.secrets.outputs.kms_key_arn
    error_message = "RDS must reuse the persistent key, not create a disposable key."
  }
}

run "one_secret_per_service" {
  assert {
    condition     = toset(values(output.database_secret_names)) == toset(["tiko/db/platform", "tiko/db/queue", "tiko/db/appointments", "tiko/db/keycloak"])
    error_message = "CYBER-625: 4 databases, each with its own login"
  }
  assert {
    condition = alltrue([
      for statement in data.aws_iam_policy_document.setup_job.statement :
      statement.sid != "DistinguishEmptyFromMalformedServiceSecrets" || (
        statement.actions == toset(["secretsmanager:DescribeSecret", "secretsmanager:ListSecretVersionIds"]) &&
        statement.resources == toset(values(data.terraform_remote_state.secrets.outputs.database_secret_arns))
      )
      ]) && length([
      for statement in data.aws_iam_policy_document.setup_job.statement : statement
      if statement.sid == "DistinguishEmptyFromMalformedServiceSecrets"
    ]) == 1
    error_message = "db-setup needs metadata reads restricted to the four persistent database containers."
  }
}

run "closed_until_the_cluster_exists" {
  assert {
    condition     = length(aws_vpc_security_group_ingress_rule.postgres_from_nodes) == 0 && length(aws_eks_pod_identity_association.setup_job) == 0
    error_message = "without a cluster nothing may reach the database"
  }
}

run "opens_to_the_nodes_only" {
  variables {
    eks_node_security_group_id = "sg-nodes"
    eks_cluster_name           = "tiko"
  }
  assert {
    condition     = aws_vpc_security_group_ingress_rule.postgres_from_nodes[0].referenced_security_group_id == "sg-nodes" && aws_vpc_security_group_ingress_rule.postgres_from_nodes[0].from_port == 5432
    error_message = "port 5432 must be open to the node security group only"
  }
}

run "backups_cannot_be_disabled" {
  command = plan
  variables { backup_retention_days = 0 }
  expect_failures = [var.backup_retention_days]
}

run "password_bearing_sql_is_excluded_from_server_log_text" {
  assert {
    condition = alltrue([
      for name, expected in {
        log_statement                     = "none", log_min_duration_statement = "-1", log_min_duration_sample = "-1",
        log_statement_sample_rate         = "0", log_min_error_statement = "panic", log_parameter_max_length = "0",
        log_parameter_max_length_on_error = "0", log_error_verbosity = "terse"
      } : one([for p in aws_db_parameter_group.postgres.parameter : p.value if p.name == name]) == expected
    ])
    error_message = "Bootstrap must not expose password-bearing statement/bind text in server logs."
  }
}

run "bootstrap_identity_and_kms_context_are_scoped" {
  command = plan
  variables { eks_cluster_name = "tiko" }
  assert {
    condition = alltrue([
      for variable, expected in {
        "aws:SourceAccount"                         = "111122223333",
        "aws:RequestTag/eks-cluster-name"           = "tiko",
        "aws:RequestTag/kubernetes-namespace"       = "db-setup",
        "aws:RequestTag/kubernetes-service-account" = "db-setup"
      } : toset(one([for c in one(data.aws_iam_policy_document.setup_job_trust.statement).condition : c.values if c.variable == variable])) == toset([expected])
    ])
    error_message = "Only the intended cluster/namespace/service account may obtain bootstrap credentials."
  }
  assert {
    condition = toset(one([
      for s in data.aws_iam_policy_document.setup_job.statement : one([
        for c in s.condition : c.values if c.variable == "kms:EncryptionContext:SecretARN"
      ]) if s.sid == "UseTheKeyThroughSecretsManager"
    ])) == toset(concat([aws_db_instance.postgres.master_user_secret[0].secret_arn], values(data.terraform_remote_state.secrets.outputs.database_secret_arns)))
    error_message = "Bootstrap decrypt/key generation must be limited to the master and four database encryption contexts."
  }
}
