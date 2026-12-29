# A3-8 - Sealed Secrets

## Current status

The local controller, demo recreation, encrypted key backup and application
Secret adoption were validated on 2026-12-09 in `kind-tiko-security-lab`. Both
`sealed-demo` and `tiko-secrets` are `Synced=True`. A3-8 remains in progress:
kind-specific Kustomize integration, Gitleaks review and team GitOps integration
are still pending.

The controller is Ready, the SealedSecret is `Synced=True`, and the generated
Opaque Secret contains the two expected demo values. Controller-side validation
accepts the original ciphertext and rejects changes to its name or namespace.

The application Secret was adopted in place: its UID is unchanged and all 15
data values compare exactly with the pre-migration snapshot. Its resourceVersion
changed as expected when annotations and ownership were updated. Application
Pods remain Ready with the same restart counts, both PVCs are Bound, and the
health and HTTP checks pass. No passwords were regenerated and the application
Secret was not deleted. The common Kustomize configuration, Minikube and EKS
were left unchanged.

Reviewable evidence: [initial proof of concept](validation/A3-8-2026-12-09-poc.txt)
and [recreation, backup and migration results](validation/A3-8-2026-12-09.txt).

## Controller installation

| Setting | Value |
| --- | --- |
| Context | `kind-tiko-security-lab` |
| Helm release | `sealed-secrets` |
| Namespace | `kube-system` |
| Controller name | `sealed-secrets-controller` |
| Chart | `sealed-secrets` version `2.22.0` |
| Controller/client | `0.41.2` / `0.41.2` |
| Chart repository | `https://bitnami.github.io/sealed-secrets` |
| Chart archive SHA256 | `1ed23bb224652aa6c8477979d4bddccd207205b27b12b120f62f360890c80606` |

The chart archive matched the digest in the official repository index. The old
`bitnami-labs.github.io` address timed out. A subsequent repository refresh also
timed out; the index obtained by the successful repository addition and the
matching downloaded archive were used. The initial image pull had a transient
Docker Desktop DNS failure; Kubernetes retried successfully without a registry
or cluster configuration change.

Local files are under the ignored `security-lab/sealed-secrets/` directory:
`controller-values.yaml`, `sealed-secrets-2.22.0.tgz`, `kind-public-cert.pem`,
`sealed-demo.yaml`, and `sealed-tiko-secrets.yaml`. These files are not currently
part of the application Kustomize bundle or team GitOps configuration. The last
file contains the 15 real values encrypted for this kind controller only; it
contains no copied Secret annotations, plaintext data or stringData template.

The values used were:

```yaml
fullnameOverride: sealed-secrets-controller
rbac:
  serviceProxier:
    create: false
    bind: false
resources:
  requests:
    cpu: 50m
    memory: 64Mi
  limits:
    cpu: 500m
    memory: 256Mi
```

The default chart would bind a controller Service proxy Role to
`system:authenticated`. That binding was disabled: the existing lab administrator
already has the access needed by kubeseal. The controller's own ServiceAccount
receives its required API permissions; the application's ServiceAccounts receive
no new permissions. All eight application accounts were checked again and remain
unable to list Secrets in `tiko`.

The controller needs a Kubernetes API token to watch SealedSecrets and manage
generated Secrets. Its identity in `kube-system` is separate from the application
identities whose token mounting was disabled in A3-4.

To reproduce installation in a prepared lab, use the values above and the pinned
chart. The actual run installed the downloaded archive after verifying its hash:

```powershell
$ctx = 'kind-tiko-security-lab'
$lab = '.\security-lab\sealed-secrets'
helm repo add sealed-secrets https://bitnami.github.io/sealed-secrets
helm pull sealed-secrets/sealed-secrets --version 2.22.0 --destination $lab
helm install sealed-secrets "$lab\sealed-secrets-2.22.0.tgz" `
  --kube-context $ctx --namespace kube-system --version 2.22.0 `
  --values "$lab\controller-values.yaml" --wait --timeout 5m
```

## Public certificate and demo

The public certificate was fetched through the authenticated API of the explicit
kind context, from `kube-system/sealed-secrets-controller`. It contains an RSA
4096-bit public key and no private key. Its DER SHA256 fingerprint is
`F31CE0B804CB52D1DB0703C565596045CA297485D88361FBDEE2F785415F4A55`.
The captured certificate is valid from 2026-12-09 to 2036-12-06; those dates do not
replace checking the controller's current certificate before subsequent sealing.

The Secret input was generated in memory with `--dry-run=client` and fictitious
values. Only the encrypted SealedSecret was saved. The demo Secret was created
by the controller, not by applying the unencrypted input. Its owner reference
points to the exact `sealed-demo` SealedSecret UID. Both decoded demo values were
compared in memory; no decoded values are present in the validation record.

```powershell
kubeseal --context $ctx --controller-name sealed-secrets-controller `
  --controller-namespace kube-system --fetch-cert |
  Set-Content -Encoding ascii "$lab\kind-public-cert.pem"

$demoSecret = kubectl --context $ctx create secret generic sealed-demo `
  --namespace tiko --from-literal=username=demo-user `
  --from-literal=password=demo-only-not-a-real-password --dry-run=client -o json
$demoSecret | kubeseal --context $ctx --cert "$lab\kind-public-cert.pem" `
  --scope strict --format yaml |
  Set-Content -Encoding ascii "$lab\sealed-demo.yaml"
Remove-Variable demoSecret

kubectl --context $ctx apply -f "$lab\sealed-demo.yaml"
kubectl --context $ctx wait --for=condition=Synced `
  sealedsecret/sealed-demo -n tiko --timeout=60s
Get-Content "$lab\sealed-demo.yaml" -Raw | kubeseal --context $ctx `
  --controller-name sealed-secrets-controller `
  --controller-namespace kube-system --validate
```

Strict-scope negative checks changed both the outer and template metadata in
memory. A renamed copy and a copy targeting `default` were rejected by
`kubeseal --validate`. Neither altered copy was applied to Kubernetes.

## Demo recreation

Only `Secret/sealed-demo` was deleted; the controller and its SealedSecret were
retained. The controller recreated the Secret in approximately 1.3 seconds.
The old UID was `317e1709-dce3-41d8-87c2-967fef3182f1`; the new UID is
`1aa04520-9270-4b3a-b1a0-a9066b9ccd2b`. Both data entries compared exactly in
memory, and the new Secret's owner reference still points to the unchanged
SealedSecret UID `9f05a69a-cdfe-494c-bd4f-05078eb441ba`.

The acceptance test checked the UID change, identical data, retained
SealedSecret and correct owner reference. This deletion test was not performed
on the application Secret.

## Encrypted sealing-key backup

All controller key Secrets selected by the label
`sealedsecrets.bitnami.com/sealed-secrets-key` were captured in memory. One TLS
Secret, `sealed-secrets-keyc8xqg`, was present and its public certificate matched
the certificate used for sealing. The JSON export was protected with Windows
DPAPI `CurrentUser` before any file write.

The encrypted file is outside Git:

```text
%USERPROFILE%\devsecops-private-backups\sealed-secrets-kind-2026-12-09-160055081Z.dpapi
```

The directory and file have protected ACLs restricted to the current Windows
user and SYSTEM. The file is 7,670 bytes. Its SHA256 is
`6E9FEDB2FAC028F14C8EC17BD8C3EEAB0B1A467B0B5944F5D74D53EE6626787F`.
DPAPI decryption in memory produced the exact original JSON. Neither the private
key export nor the recovered plaintext was saved to disk or printed.

To verify local recovery, use the same Windows user/profile and decrypt in memory:

```powershell
Add-Type -AssemblyName System.Security
$backupFile = Join-Path $env:USERPROFILE (
  'devsecops-private-backups\sealed-secrets-kind-2026-12-09-160055081Z.dpapi'
)
$recoveredBytes = [Security.Cryptography.ProtectedData]::Unprotect(
  [IO.File]::ReadAllBytes($backupFile), $null,
  [Security.Cryptography.DataProtectionScope]::CurrentUser
)
# Keep recovered key material in memory; do not print it or write it into Git.
[Array]::Clear($recoveredBytes, 0, $recoveredBytes.Length)
Remove-Variable recoveredBytes
```

This verifies local decryption and integrity, not a full disaster recovery
exercise. DPAPI depends on the Windows account/profile; this file alone does not
provide recovery after complete loss of the computer. A recoverable protected
copy in the team's approved vault and a restoration test on an independent
cluster remain handoff requirements. Refresh the key backup after controller
key renewal before depending on newly sealed resources.

## Adoption of the application Secret

Migration proceeded only after the demo recreation and key-backup checks passed.
The current public certificate was fetched again and confirmed to be included
in the verified backup. The existing Secret was read into memory; a clean input
contained only its name, namespace, type and data, with no original annotations
or server-managed metadata.

The clean input was sealed with `--scope strict` into
`security-lab/sealed-secrets/sealed-tiko-secrets.yaml`. The manifest contains
exactly 15 encrypted entries. The controller accepted `kubeseal --validate`
before adoption was enabled. A resourceVersion precondition on the annotation
guarded against overwriting a concurrently modified Secret.

The adoption operations were:

```powershell
# $originalVersion is captured from the pre-migration Secret, not hard-coded.
kubectl --context $ctx annotate secret tiko-secrets -n tiko `
  sealedsecrets.bitnami.com/managed=true --overwrite `
  --resource-version=$originalVersion
kubectl --context $ctx apply -f "$lab\sealed-tiko-secrets.yaml"
kubectl --context $ctx wait --for=condition=Synced `
  sealedsecret/tiko-secrets -n tiko --timeout=60s
```

After synchronization, a case-sensitive comparison of every data key and value
found zero differences. Both snapshots contain 15 entries. Secret UID
`54191bac-4e44-439b-8534-bab2d062124c` was preserved. Its owner reference now
points to `SealedSecret/tiko-secrets`, UID
`f84d6c6f-1f4f-4ec6-b3f6-4d93f393967d`.

Ownership introduces a deletion dependency: deleting this SealedSecret can
garbage-collect the application Secret. Protect the resource against unintended
deletion/pruning when preparing the GitOps configuration. The common Kustomize
bundle still references `secret.yaml`; the dedicated kind integration must
reconcile that entry with the encrypted desired state before that bundle is
used for this managed Secret. No common Kustomize change was made in this phase.

Post-migration verification passed: seven application Pods Ready, bootstrap Job
complete, unchanged restart counts, both PVCs Bound, and all four gateway/business
health probes `UP`. The frontend and three authenticated read routes return
HTTP 200; four unauthenticated API routes return HTTP 401. These checks used the
existing loopback frontend forward and an OAuth token kept in memory; no
application rollout or credential rotation was performed.

## Remaining acceptance work

- [x] Install the Helm controller in the kind lab.
- [x] Fetch and inspect its public certificate.
- [x] Create an independent encrypted demo.
- [x] Verify automatic decryption and strict name/namespace binding.
- [x] Delete only the generated demo Secret and prove automatic recreation.
- [x] Back up private sealing keys outside Git and verify local DPAPI recovery.
- [x] Adopt the 15 live `tiko-secrets` values with identical credentials and no rollout.
- [ ] Arrange a portable protected team backup and test independent-cluster recovery.
- [ ] Integrate the appropriate encrypted manifests and controller configuration
  into Kustomize/GitOps after confirming the team destination.
- [ ] Perform the final plaintext-secret audit before publication.
- [x] Record the controller, recreation, backup and migration procedures and evidence.
- [ ] Publish the contribution, obtain review and validate the target environment.

The next implementation step is a kind-specific Kustomize configuration and the
final plaintext-secret/Git history audit. Publishing and GitOps integration
remain separate team handoff work. This lab ciphertext cannot be assumed to work
with an EKS controller using different keys. Browser sign-in and business-write
workflows, a controller-key restoration on another cluster, and an off-machine
disaster recovery exercise have not been validated here.

## References

- [Official Helm installation and controller naming](https://github.com/bitnami/sealed-secrets#helm-chart)
- [Official scope definitions](https://github.com/bitnami/sealed-secrets#scopes)
- [Official Helm chart](https://github.com/bitnami/sealed-secrets/tree/main/helm/sealed-secrets)
- [Official adoption of an existing Secret](https://github.com/bitnami/sealed-secrets#managing-existing-secrets)
- [Official key-backup procedure](https://github.com/bitnami/sealed-secrets#how-can-i-do-a-backup-of-my-sealedsecrets)
