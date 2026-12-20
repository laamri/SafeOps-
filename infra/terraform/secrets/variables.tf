variable "region" {
  type    = string
  default = "eu-north-1"
}

variable "project" {
  type    = string
  default = "tiko"
}

variable "owner" {
  type    = string
  default = "maryam"
}

variable "env" {
  type    = string
  default = "dev"
}

variable "database_keys" {
  description = "Must match the keys of data.var.databases. Names remain stable across cluster recreation."
  type        = set(string)
  default     = ["platform", "queue", "appointments", "keycloak"]
}
