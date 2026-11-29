# A3-4 - Kubernetes RBAC and least privilege

Phase 1 completed on 2026-11-29, on branch `axe5-sayf`, against context
`kind-tiko-security-lab`, namespace `tiko`. This records the initial identity
creation and verification requested in steps 4-7. The complete workload and human
RBAC implementation remains pending.

## Baseline and binding review

Before the change, `tiko` contained only the `default` ServiceAccount and no Roles
or RoleBindings. The default account was denied all three baseline operations:
listing Secrets in `tiko`, creating Pods in `tiko`, and listing Pods in
`kube-system`.

The cluster binding inventory contains the existing `cluster-admin` bindings for
`system:masters` and `kubeadm:cluster-admins`. No binding granting either of those
roles to a Tiko ServiceAccount was observed. Existing administrator and system
bindings were preserved. The audit also records the rules of the standard roles
bound to authenticated users and ServiceAccounts; discovery and self-access
reviews remain available. This is a local lab snapshot, not an EKS audit.

Evidence: [baseline and binding inventory](../evidence/A3-4-rbac-before.txt).

## Dedicated workload identities

[serviceaccounts.yaml](../k8s/security/serviceaccounts.yaml) creates these accounts
with `automountServiceAccountToken: false`:

| Workload | ServiceAccount | Application resource permissions granted |
| --- | --- | --- |
| API Gateway | `sa-api-gateway` | None |
| Queue Service | `sa-queue-service` | None |
| Appointment Service | `sa-appointment-service` | None |
| Profile Notification | `sa-profile-notification` | None |
| Frontend | `sa-frontend` | None |
| PostgreSQL | `sa-postgres` | None |
| Keycloak | `sa-keycloak` | None |
| Keycloak Bootstrap Job | `sa-keycloak-bootstrap` | None |

No workload Roles or RoleBindings are needed for the application calls observed
in these manifests. Kubernetes supplies `secretKeyRef` values without granting
the application permission to read Secret resources through the API.

The full `k8s/keycloak-bootstrap.sh` and its Job manifest were reviewed. The script
uses `kcadm.sh` to configure Keycloak and writes `gateway.properties` into an
`emptyDir`; no Kubernetes API access was found. The search term `serviceaccount`
matches Keycloak's `serviceAccountsEnabled` client option, which concerns OAuth
clients rather than Kubernetes ServiceAccounts.

## Apply and reproduce checks

Run from the repository root in PowerShell. Both server dry-run and actual apply
were successful for all eight accounts; the namespace now contains nine accounts
including `default`.

```powershell
$ctx = 'kind-tiko-security-lab'
$ns = 'tiko'
kubectl --context $ctx apply --dry-run=server -f .\k8s\security\serviceaccounts.yaml
kubectl --context $ctx apply -f .\k8s\security\serviceaccounts.yaml
kubectl --context $ctx get serviceaccounts -n $ns
```

Evidence: [server validation and apply](../evidence/A3-4-rbac-apply.txt).

These checks passed for **each of the eight dedicated accounts**:

| Check | Expected | Observed |
| --- | --- | --- |
| List Secrets in `tiko` | `no` | `no` for all eight |
| Create Pods in `tiko` | `no` | `no` for all eight |
| List Pods in `kube-system` | `no` | `no` for all eight |
| Patch Deployments in `tiko` | `no` | `no` for all eight |
| ServiceAccount automatic token mounting | `false` | `false` for all eight |
| Create a self-subject access review | `yes` | `yes` for all eight |

The positive check exercises the existing permission to query one's own access;
it does not grant access to application resources. Tests include all normal
ServiceAccount groups so group-based grants are included in authorization checks.
The evidence checks both output and exit status: a `can-i` denial returns `no`
and exit code 1, which must not be confused with a connectivity or server error.

For example, repeat for each account listed above:

```powershell
$sa = 'sa-api-gateway'
$identity = @(
    "--as=system:serviceaccount:${ns}:${sa}"
    '--as-group=system:authenticated'
    '--as-group=system:serviceaccounts'
    "--as-group=system:serviceaccounts:${ns}"
)
kubectl --context $ctx auth can-i list secrets -n $ns @identity
kubectl --context $ctx auth can-i create pods -n $ns @identity
kubectl --context $ctx auth can-i list pods -n kube-system @identity
kubectl --context $ctx auth can-i patch deployments.apps -n $ns @identity
kubectl --context $ctx get sa $sa -n $ns -o 'jsonpath={.automountServiceAccountToken}'
kubectl --context $ctx auth can-i create selfsubjectaccessreviews.authorization.k8s.io --all-namespaces @identity
```

Running impersonation checks requires the existing administrator identity.
No tokens, credentials or application Secrets were read to collect the evidence.

Evidence: [48 live checks and bootstrap review](../evidence/A3-4-rbac-tests.txt).

## Remaining implementation

Creating the accounts does not assign them to workloads. As requested for this
phase, workload manifests and `k8s/kustomization.yaml` have not been modified;
the accounts must currently be applied separately. No application workloads
exist in the lab namespace, so actual Pod token mounts and application behavior
have not been verified. A future Pod-level automatic-mount setting can override
the ServiceAccount setting and must also be checked during integration.

- [x] Collect baseline and binding evidence.
- [x] Create eight dedicated ServiceAccounts.
- [x] Validate initial ServiceAccount permissions and token settings.
- [ ] Assign ServiceAccounts and disable token mounting in all eight workloads.
- [ ] Create human viewer and developer Roles.
- [ ] Create the corresponding namespace RoleBindings.
- [ ] Complete the administrator access review for the target environment.
- [ ] Integrate the security resources into Kustomize.
- [ ] Deploy and verify workload functionality.
- [ ] Inspect actual Pods for the absence of automatic API token mounts.
- [ ] Collect final evidence and update this document.
- [ ] Commit and publish the reviewed implementation.

The proposed human permissions are namespace-scoped read access for viewers and
limited operational access for developers, without arbitrary Deployment changes,
Secret reads, exec or RBAC writes. Exact Roles and group subjects remain to be
defined in the next phase. Authorized platform administrators retain their
existing access; no additional cluster-admin binding was created.
