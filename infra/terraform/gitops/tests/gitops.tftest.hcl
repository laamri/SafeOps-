# No AWS access: the providers and the platform state are mocked. Run with `terraform test`.

mock_provider "aws" {
  mock_data "aws_caller_identity" { defaults = { account_id = "111122223333" } }
  mock_data "aws_eks_cluster" {
    defaults = { endpoint = "https://cluster.invalid", certificate_authority = [{ data = "dGVzdA==" }] }
  }
}

mock_provider "helm" {}

override_data {
  target = data.terraform_remote_state.platform
  values = {
    outputs = {
      cluster_name = "tiko"
      image_repository_urls = {
        frontend      = "111122223333.dkr.ecr.eu-north-1.amazonaws.com/tiko/frontend"
        queue-service = "111122223333.dkr.ecr.eu-north-1.amazonaws.com/tiko/queue-service"
      }
    }
  }
}

run "argocd_is_not_public" {
  command = plan
  assert {
    condition     = yamldecode(helm_release.argocd.values[0]).server.service.type == "ClusterIP" && !can(yamldecode(helm_release.argocd.values[0]).server.ingress)
    error_message = "Argo CD is only reached with kubectl port-forward (CYBER-631)"
  }
  assert {
    condition     = can(regex("^[0-9]+\\.[0-9]+\\.[0-9]+$", helm_release.argocd.version))
    error_message = "the chart version must be pinned"
  }
}

run "tiko_is_deployed_from_git" {
  command = plan
  assert {
    condition = toset(yamldecode(helm_release.applications.values[0]).applications.tiko.source.kustomize.images) == toset([
      "tiko/frontend=111122223333.dkr.ecr.eu-north-1.amazonaws.com/tiko/frontend:*",
      "tiko/queue-service=111122223333.dkr.ecr.eu-north-1.amazonaws.com/tiko/queue-service:*",
    ])
    error_message = "the images come from ECR and keep the tag written in Git"
  }
  assert {
    condition     = fileexists("../../../${yamldecode(helm_release.applications.values[0]).applications.tiko.source.path}/kustomization.yaml")
    error_message = "the path read by Argo CD does not exist in this repository"
  }
}
