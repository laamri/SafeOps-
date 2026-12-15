<!-- Story CYBER-633 - owner: Hiba -->
# security/wazuh-agent

Wazuh agent on every EKS node (DaemonSet), sending events to the Wazuh manager of
`infra/terraform/modules/wazuh` through its internal NLB. Deployed by Argo CD (automated sync, prune, selfHeal).

Jira: CYBER-633 (Wazuh part)

> **Cannot be tested without the manager.** `WAZUH_MANAGER_SERVER` in `manifests/daemonset.yaml` is the placeholder
> `REPLACE_ME_WAZUH_NLB_DNS_NAME` until the Terraform output `nlb_dns_name` exists. Until then the pods start and
> retry the enrollment forever (no harm, but no data).

## What is deployed (namespace `wazuh-agent`)

| Resource | Role |
|---|---|
| `ExternalSecret` `wazuh-agent-enrollment` (sync wave -1) | enrollment password from Secrets Manager `tiko-wazuh/agent-enrollment` |
| `ServiceAccount` `wazuh-agent` | no API token mounted |
| `ConfigMap` `wazuh-agent-config` | `ossec.conf`: file integrity of the node `/etc`, `/usr/bin`, `/usr/sbin`; node audit log; no active response |
| `DaemonSet` `wazuh-agent` | official image `wazuh/wazuh-agent:4.14.11` pinned by digest, one pod per node, host paths read-only under `/host` |

Approach: the official Wazuh agent image as a DaemonSet (the agent image Wazuh publishes; I found no official
Helm chart for agents). Container runtime threats are Falco's job; the agent covers the node itself.

## Ports and flow

```text
wazuh-agent pod (node IP, node SG) ─ TCP 1515 enrollment (password) ─► internal NLB ─► manager
                                   ─ TCP 1514 events (AES)         ─► internal NLB ─► manager
```

## Filling the placeholders

1. Apply the Wazuh module (not done), then `terraform output -raw nlb_dns_name`.
2. Put it in `manifests/daemonset.yaml` (`WAZUH_MANAGER_SERVER`).
3. `replace-me-cluster-secret-store` in `manifests/externalsecret-enrollment.yaml`: the ClusterSecretStore of the platform.
4. If the module's `name_prefix` is not `tiko-wazuh`, change the secret key `tiko-wazuh/agent-enrollment`.

## Verified locally / not verified

- Verified: the official image with this `ossec.conf` (Docker, fake manager address): placeholders replaced,
  `authd.pass` written, all agent daemons running, the liveness command succeeds, enrollment retried.
- NOT verified: enrollment and events with a real manager, the node audit log path on EKS nodes, behaviour on
  Bottlerocket (read-only host, no `/var/log/audit`), the Argo CD sync.

## Platform requirements (Aya)

| Need | Why |
|---|---|
| Pod Security `privileged` on `wazuh-agent` (set by the Application) | hostPath volumes |
| Kyverno exception: hostPath `/etc`, `/usr/bin`, `/usr/sbin`, `/var/log` (read-only), `/var/lib/wazuh-agent/client.keys` (read-write), `runAsUser: 0` | node file integrity, agent key kept across restarts |
| Image `docker.io/wazuh/wazuh-agent` | if Kyverno only accepts signed images, add an exception |
| External Secrets read access to `tiko-wazuh/agent-enrollment` only | the admin secret `tiko-wazuh/credentials` must stay out of the cluster |

The three Trivy checks these needs trigger (`AVD-KSV-0014` read-only root filesystem, `AVD-KSV-0118` security
context, `AVD-KSV-0121` hostPath) are accepted for this DaemonSet only, in `.trivyignore.yaml` at the root.
