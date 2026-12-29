# No AWS access: the providers, the platform state and the ECR repositories are mocked. Run with `terraform test`.

mock_provider "aws" {
  mock_data "aws_caller_identity" { defaults = { account_id = "111122223333" } }
  # permanent repositories of bootstrap, plus one of another project that Argo CD must ignore
  mock_data "aws_ecr_repositories" { defaults = { names = ["tiko/queue-service", "other/app", "tiko/frontend"] } }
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
    error_message = "the images come from the tiko ECR repositories and keep the tag written in Git"
  }
  assert {
    condition     = fileexists("../../../${yamldecode(helm_release.applications.values[0]).applications.tiko.source.path}/kustomization.yaml")
    error_message = "the path read by Argo CD does not exist in this repository"
  }
}
