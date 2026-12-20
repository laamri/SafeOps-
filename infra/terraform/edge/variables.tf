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

variable "domain_name" {
  description = "Domain of the platform, the same as domain_name in bootstrap: portal at the apex, auth.<domain> for Keycloak, <organization>.<domain>"
  type        = string
  default     = "maw3id.lat"
}

variable "keycloak_realm" {
  description = "The only Keycloak realm reachable from the Internet"
  type        = string
  default     = "tiko"
}

variable "requests_per_5_minutes" {
  description = "Requests accepted from one IP address in 5 minutes, then it is blocked. A whole classroom or jury can share one address."
  type        = number
  default     = 3000
}
