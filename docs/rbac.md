# A3-4 - Kubernetes RBAC and least privilege

Phases 1 and 2 validated on 2026-11-29, on branch `axe5-sayf`, against context
`kind-tiko-security-lab`, namespace `tiko`. Dedicated workload identities and human
RBAC are configured, with workload assignments validated in the rendered manifests.
Application deployment, actual Pod token mounts, and functional tests remain
pending. A3-4 is not yet complete.

Evidence links refer to local snapshots in `evidence/`. The repository currently
ignores that directory, so these files are not included in Git commits.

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

The following phase 1 commands run from the repository root in PowerShell.
Both server dry-run and actual apply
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

## Phase 2: workload assignment and Kustomize

All eight workload Pod templates now explicitly set `serviceAccountName` to the
account in the table above and `automountServiceAccountToken: false`. This covers
six Deployments, the PostgreSQL StatefulSet, and the Keycloak bootstrap Job.
The API Gateway already had these fields at the start of phase 2; the other seven
manifests were updated. All other workload configuration was preserved.

`k8s/kustomization.yaml` includes `security/serviceaccounts.yaml`,
`security/roles.yaml`, and `security/rolebindings.yaml`. The existing `secret.yaml`
is retained for A3-8. The local Kustomize build passed; parsed output verified all
eight Pod identities, disabled token settings on both Pods and ServiceAccounts,
and the two Roles and two RoleBindings in `tiko`.

Only the security Roles and RoleBindings were applied during phase 2.
**The full Kustomize bundle was not applied.** Rendered Secret values were neither
displayed nor saved in evidence. Bootstrap script review again found only
Keycloak API calls; its `serviceAccountsEnabled` options concern OAuth clients.

Evidence: [Kustomize and workload validation](../evidence/A3-4-rbac-kustomize.txt).

## Phase 2: human permissions

[roles.yaml](../k8s/security/roles.yaml) defines `tiko-viewer` with read access to
Pods, Services, Events, PVCs, Deployments, ReplicaSets, StatefulSets, Jobs,
Ingresses and NetworkPolicies, plus `get` on `pods/log`. `tiko-developer` adds only
`delete` on individual Pods.

[rolebindings.yaml](../k8s/security/rolebindings.yaml) grants `tiko-viewer` to
`tiko-viewers` and `tiko-developers`; a second binding grants `tiko-developer` to
`tiko-developers`. Permissions are additive. Deleting Pods can interrupt service,
especially for standalone Pods and single-replica workloads.

| Operation | Viewer | Developer | Existing platform admin |
| --- | --- | --- | --- |
| List Pods, view Services and Deployments | Yes | Yes | Yes |
| Read Pod logs | Yes | Yes | Yes |
| Delete individual Pods | No | Yes | Yes |
| Create Pods or Deployments | No | No | Yes |
| Modify Deployments | No | No | Yes |
| Execute commands in containers | No | No | Yes |
| Read Secrets | No | No | Yes |
| Modify RBAC | No | No | Yes |
| Manage nodes | No | No | Yes |
| Scope | `tiko` | `tiko` | Cluster |

The admin column describes the existing `cluster-admin` rules. The audit recorded
all ClusterRoles, wildcard permissions in `cluster-admin`, and the subjects of
both existing administrator bindings. The complete ClusterRoleBinding inventory
was identical before and after applying the new namespaced RBAC. No new
ClusterRole or ClusterRoleBinding was created, and no existing binding was edited.

Evidence: [administrator audit](../evidence/A3-4-rbac-admin-audit.txt) and
[human RBAC server validation and apply](../evidence/A3-4-rbac-human-apply.txt).

The groups are authorization subjects; these manifests do not create human
accounts or authenticate group membership. Tests impersonate `viewer-test` in
`tiko-viewers` and `developer-test` in `tiko-developers`, including the normal
`system:authenticated` group. Real identity and group mapping remains a future
cluster authentication step. Application Keycloak login is separate.

All **12 requested human authorization checks passed**, along with 24 additional
checks covering the rest of the policy matrix, namespace isolation, and denial
of bulk Pod deletion. Every test asserted the exact `yes`/`no` response and exit
status. These were authorization queries; no actual Pod deletion, exec, Secret
read, RBAC change, or node modification was performed by the tests.

Evidence: [36 human authorization tests](../evidence/A3-4-rbac-human-tests.txt).

To reproduce the phase 2 apply and representative checks in PowerShell:

```powershell
$ctx = 'kind-tiko-security-lab'
$ns = 'tiko'
kubectl --context $ctx apply --dry-run=server -f .\k8s\security\roles.yaml -f .\k8s\security\rolebindings.yaml
kubectl --context $ctx apply -f .\k8s\security\roles.yaml -f .\k8s\security\rolebindings.yaml
kubectl --context $ctx get roles,rolebindings -n $ns
kubectl --context $ctx auth can-i list pods -n $ns --as=viewer-test --as-group=tiko-viewers --as-group=system:authenticated
kubectl --context $ctx auth can-i delete pods -n $ns --as=viewer-test --as-group=tiko-viewers --as-group=system:authenticated
kubectl --context $ctx auth can-i delete pods -n $ns --as=developer-test --as-group=tiko-developers --as-group=system:authenticated
kubectl --context $ctx auth can-i get secrets -n $ns --as=developer-test --as-group=tiko-developers --as-group=system:authenticated
kubectl kustomize .\k8s\ | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Kustomize validation failed' }
```

The four representative answers are `yes`, `no`, `yes`, `no`. Full commands for
all 36 tests are recorded in the evidence. Do not apply the full bundle until
the application images and lab test credentials are prepared.

## Remaining implementation

The current phase's nine requested steps are complete. No application workloads
exist in the lab namespace, so actual Pod identities, token mounts and application
behavior have not been verified. Pod-level token settings and any explicit token
volumes must be checked on actual Pods after deployment. Target EKS access and
authentication require separate validation; the local audit does not prove them.

- [x] Collect baseline and binding evidence.
- [x] Create eight dedicated ServiceAccounts.
- [x] Validate initial ServiceAccount permissions and token settings.
- [x] Assign ServiceAccounts and disable token mounting in all eight workload manifests.
- [x] Create human viewer and developer Roles.
- [x] Create the corresponding namespace RoleBindings.
- [x] Audit existing ClusterRoles and administrator bindings in the kind lab.
- [x] Apply the human RBAC and validate all 12 requested authorization checks.
- [x] Integrate security resources into Kustomize and validate rendered assignments.
- [ ] Deploy and verify workload functionality.
- [ ] Inspect actual Pods for the absence of automatic API token mounts.
- [ ] Collect final evidence and update this document.
- [ ] Commit and publish the reviewed implementation.

Keep A3-4 open until the real workload identities, lack of unnecessary token
mounts, and application functionality have been validated. Phase 2 changes are
not yet committed or published.
