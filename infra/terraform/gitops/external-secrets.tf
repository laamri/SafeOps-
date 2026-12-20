resource "helm_release" "external_secrets" {
  name             = "external-secrets"
  repository       = "https://charts.external-secrets.io"
  chart            = "external-secrets"
  version          = "2.15.0"
  namespace        = "external-secrets"
  create_namespace = true
  wait             = true
  atomic           = true
  timeout          = 600

  values = [yamlencode({
    installCRDs                  = true
    processClusterStore          = true
    processClusterExternalSecret = false
    processPushSecret            = false
    processClusterPushSecret     = false
    serviceAccount = {
      create = true
      name   = "external-secrets"
    }
    resources = {
      requests = { cpu = "50m", memory = "128Mi" }
      limits   = { cpu = "500m", memory = "256Mi" }
    }
  })]
}
