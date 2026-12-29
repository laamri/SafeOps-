output "cluster_name" {
  description = "Name of the EKS cluster (eks_cluster_name of the data root)"
  value       = module.eks.cluster_name
}

output "node_security_group_id" {
  description = "Security group of the nodes (eks_node_security_group_id of the data and wazuh roots)"
  value       = module.eks.node_security_group_id
}

output "kubeconfig_command" {
  description = "Command that gives kubectl access to the cluster"
  value       = "aws eks update-kubeconfig --name ${module.eks.cluster_name} --region ${var.region}"
}
