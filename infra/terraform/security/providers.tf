provider "aws" {
  # The project's Region is assigned by AWS and cannot be changed (new AWS experience)
  region = var.region

  default_tags {
    tags = {
      project = var.project
      owner   = var.owner
      env     = var.env
    }
  }
}
