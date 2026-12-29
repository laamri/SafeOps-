terraform {
  required_version = ">= 1.10"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }

  # Partial configuration: bucket, region, KMS key and locking come from ../backend.hcl
  # (written from the bootstrap outputs):  terraform init -backend-config=../backend.hcl
  backend "s3" {
    key = "security/terraform.tfstate"
  }
}
