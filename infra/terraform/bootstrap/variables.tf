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

variable "monthly_budget_usd" {
  description = "Monthly cost of the Tiko project account that triggers the alerts, in USD (the 100 USD of credits are shared with the other project)"
  type        = number
  default     = 50

  validation {
    condition     = var.monthly_budget_usd > 0
    error_message = "monthly_budget_usd must be greater than 0."
  }
}

variable "budget_alert_emails" {
  description = "Addresses that receive the budget alerts (the whole team). Set them in terraform.tfvars (git-ignored), never in Git."
  type        = list(string)

  validation {
    condition     = length(var.budget_alert_emails) > 0
    error_message = "Give at least one address in budget_alert_emails."
  }
}

variable "budget_alert_thresholds" {
  description = "Alert thresholds, in percent of monthly_budget_usd"
  type        = list(number)
  default     = [50, 80, 100]
}

variable "domain_name" {
  description = "Domain bought at the registrar, without www (example: maw3id.lat). Empty: no DNS zone is created."
  type        = string
  default     = ""

  validation {
    condition     = var.domain_name == "" || can(regex("^([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}$", var.domain_name))
    error_message = "domain_name must be a lowercase domain such as maw3id.lat, without https:// or a final dot."
  }
}

variable "ci_user_name" {
  description = "Existing IAM user of GitHub Actions, which receives the right to push images. Empty: the policy is created but attached to nobody."
  type        = string
  default     = "github-actions-terraform"
}

variable "image_repositories" {
  description = "One ECR repository per image, named <project>/<image>"
  type        = set(string)
  default = [
    "api-gateway",
    "appointment-service",
    "estimation-service",
    "frontend",
    "notification-service",
    "onboarding-service",
    "organization-service",
    "queue-service",
    "ticket-service",
    "user-service",
  ]
}
