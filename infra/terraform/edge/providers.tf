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

data "aws_eks_cluster" "main" {
  name = data.terraform_remote_state.platform.outputs.cluster_name
}

# the token comes from the AWS CLI at each run, so it is never in the state
provider "helm" {
  kubernetes = {
    host                   = data.aws_eks_cluster.main.endpoint
    cluster_ca_certificate = base64decode(data.aws_eks_cluster.main.certificate_authority[0].data)
    exec = {
      api_version = "client.authentication.k8s.io/v1beta1"
      command     = "aws"
      args        = ["eks", "get-token", "--cluster-name", data.aws_eks_cluster.main.name, "--region", var.region]
    }
  }
}
