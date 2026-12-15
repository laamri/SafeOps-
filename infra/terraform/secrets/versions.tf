terraform {
  required_version = ">= 1.10"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
  # Persistent: never include this root in session.sh's disposable roots.
  backend "s3" {
    key = "secrets/terraform.tfstate"
  }
}
