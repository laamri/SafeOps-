# A5-4 - CIS Kubernetes benchmark

The current results, reproducible hardening procedure, remaining gaps and future
EKS scope are documented in [kube-bench.md](kube-bench.md).

Historical validation records:

- [Initial baseline](validation/A5-4-2026-12-11.txt)
- [Kubelet permission changes](validation/A5-4-kubelet-permissions-2026-12-11.txt)
- [Final local comparison](validation/A5-4-final-2026-12-11.txt)

Raw reports and private node backups remain outside Git. The final local result
is 106 PASS, 7 FAIL and 68 WARN; this does not establish full CIS compliance.
