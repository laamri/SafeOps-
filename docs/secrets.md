# A3-8 - Sealed Secrets

## Current status

The initial local proof of concept was completed on 2026-12-09 in
`kind-tiko-security-lab`. This covers sections 3, 4 and 5 of the supplied plan:
controller installation, public certificate retrieval, and creation and automatic
decryption of a fictitious `sealed-demo` Secret. A3-8 remains in progress.

The controller is Ready, the SealedSecret is `Synced=True`, and the generated
Opaque Secret contains the two expected demo values. Controller-side validation
accepts the original ciphertext and rejects changes to its name or namespace.

The existing `tiko-secrets` has the same UID and resourceVersion as before the
installation and still has 15 entries. Application Pods remain Ready with the
same restart counts. No application Secret was migrated, no private key was
exported, and neither Minikube nor EKS was changed.

Reviewable evidence: [initial A3-8 validation record](validation/A3-8-2026-12-09-poc.txt).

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
`controller-values.yaml`, `sealed-secrets-2.22.0.tgz`, `kind-public-cert.pem`, and
`sealed-demo.yaml`. These files are not currently part of the application
Kustomize bundle or team GitOps configuration.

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

## Remaining acceptance work

- [x] Install the Helm controller in the kind lab.
- [x] Fetch and inspect its public certificate.
- [x] Create an independent encrypted demo.
- [x] Verify automatic decryption and strict name/namespace binding.
- [ ] Delete only the generated demo Secret and prove automatic recreation.
- [ ] Back up the controller's private sealing keys outside Git and verify recovery.
- [ ] Migrate the 15 live `tiko-secrets` values without changing their values.
- [ ] Integrate the appropriate encrypted manifests and controller configuration
  into Kustomize/GitOps after confirming the team destination.
- [ ] Perform the final plaintext-secret audit before publication.
- [x] Record the initial procedure and evidence; extend them for the remaining tests.
- [ ] Publish the contribution, obtain review and validate the target environment.

The next acceptance test is recreation of the independent demo Secret. The real
application Secret remains outside this test. Complete key backup and recovery
planning before migrating the application credentials. The public certificate
export is not a private-key backup, and this lab ciphertext cannot be assumed to
work with an EKS controller using different keys.

## References

- [Official Helm installation and controller naming](https://github.com/bitnami/sealed-secrets#helm-chart)
- [Official scope definitions](https://github.com/bitnami/sealed-secrets#scopes)
- [Official Helm chart](https://github.com/bitnami/sealed-secrets/tree/main/helm/sealed-secrets)
