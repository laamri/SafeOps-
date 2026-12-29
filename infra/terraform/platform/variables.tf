variable "region" {
  description = "Region of the Tiko project account (AWS Settings > Project > Overview > Region)"
  type        = string
  default     = "eu-north-1"
}

variable "project" {
  description = "Value of the project tag and prefix of resource names"
  type        = string
  default     = "tiko"
}

variable "owner" {
  description = "Value of the owner tag"
  type        = string
  default     = "maryam"
}

variable "env" {
  description = "Value of the env tag"
  type        = string
  default     = "dev"
}

variable "kubernetes_version" {
  description = "EKS version. Keep one in standard support: extended support costs several times more per hour."
  type        = string
  default     = "1.36"
}

variable "api_allowed_cidrs" {
  description = "Public IP addresses of the team, as CIDR blocks (example: 203.0.113.10/32), the only ones that reach the Kubernetes API from outside. Set them in terraform.tfvars (git-ignored)."
  type        = list(string)

  validation {
    condition     = length(var.api_allowed_cidrs) > 0 && alltrue([for cidr in var.api_allowed_cidrs : can(cidrnetmask(cidr)) && try(tonumber(split("/", cidr)[1]) >= 16, false)])
    error_message = "Give at least one IPv4 block of /16 or smaller, such as 203.0.113.10/32. The Kubernetes API must not be open to the Internet."
  }
}

variable "node_instance_types" {
  description = "Instance type of the nodes. m7i-flex.large (2 vCPU, 8 GiB) is in the Free Plan list of the account, t3.medium and t3.large are not (docs/acces-eks.md)."
  type        = list(string)
  default     = ["m7i-flex.large"]
}

variable "node_count" {
  description = "Number of nodes"
  type        = number
  default     = 2

  validation {
    condition     = var.node_count >= 1 && var.node_count <= 4
    error_message = "node_count must be between 1 and 4: every node is billed by the hour."
  }
}

variable "enable_irsa" {
  description = "Also create the OIDC provider of the cluster (IRSA). Pods use EKS Pod Identity by default, which needs no OIDC provider."
  type        = bool
  default     = false
}
