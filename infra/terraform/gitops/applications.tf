# The ECR repositories are permanent (bootstrap/ecr.tf): read their names in the account, never written in Git.
data "aws_ecr_repositories" "all" {}

locals {
  registry           = "${data.aws_caller_identity.current.account_id}.dkr.ecr.${var.region}.amazonaws.com"
  image_repositories = sort([for name in data.aws_ecr_repositories.all.names : name if startswith(name, "${var.project}/")])
}

# The application of infra/gitops/apps/tiko. A separate release: the Application type only exists once Argo CD
# is installed.
resource "helm_release" "applications" {
  name       = "applications"
  repository = "https://argoproj.github.io/argo-helm"
  chart      = "argocd-apps"
  version    = "2.0.10"
  namespace  = helm_release.argocd.namespace

  values = [yamlencode({
    applications = {
      tiko = {
        project = "default"
        # compare with the result of a server-side apply: otherwise the defaults added by Kubernetes look like changes
        additionalAnnotations = { "argocd.argoproj.io/compare-options" = "ServerSideDiff=true" }
        # removing the application also removes what it deployed
        finalizers = ["resources-finalizer.argocd.argoproj.io"]

        source = {
          repoURL        = var.repository_url
          targetRevision = var.repository_revision
          path           = "infra/gitops/apps/tiko/overlays/prod"
          kustomize = {
            # The address of the registry contains the account id, which stays out of Git.
            # "*" keeps the tag written in the overlay by the CI.
            images = [
              for name in local.image_repositories : "${name}=${local.registry}/${name}:*"
            ]
          }
        }

        destination = {
          server    = "https://kubernetes.default.svc"
          namespace = var.project
        }

        syncPolicy = {
          automated = { prune = true, selfHeal = true }
          syncOptions = [
            "ServerSideApply=true",
            # ExternalSecret and TargetGroupBinding only exist once External Secrets and the edge root are installed
            "SkipDryRunOnMissingResource=true",
          ]
          retry = { limit = 5, backoff = { duration = "10s", factor = 2, maxDuration = "3m" } }
        }
      }
    }
  })]
}
