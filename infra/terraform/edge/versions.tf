terraform {
  required_version = ">= 1.10"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
    helm = {
      source  = "hashicorp/helm"
      version = "~> 3.3"
    }
  }

  # Partial configuration: bucket, region, KMS key and locking come from ../backend.hcl
  # (written from the bootstrap outputs):  terraform init -backend-config=../backend.hcl
  backend "s3" {
    key = "edge/terraform.tfstate"
  }
}
