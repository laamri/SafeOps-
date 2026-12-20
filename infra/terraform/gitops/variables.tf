variable "region" {
  description = "AWS region"
  type        = string
  default     = "eu-north-1"
}

variable "project" {
  description = "Project name and EKS cluster name"
  type        = string
  default     = "tiko"
}

variable "argocd_chart_version" {
  description = "Pinned Argo CD Helm chart version"
  type        = string
  default     = "10.11.7"
}

variable "repository_url" {
  description = "Git repository read by Argo CD. It is public: no credential"
  type        = string
  default     = "https://github.com/QuantumByte2007/SafeOps-.git"
}

variable "repository_revision" {
  description = "Branch, tag or commit to deploy. HEAD is the default branch"
  type        = string
  default     = "HEAD"
}
