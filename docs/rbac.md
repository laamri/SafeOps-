# A3-4 - Kubernetes RBAC and least privilege

**Local technical validation completed on 2026-12-09**, on branch `axe5-sayf`,
against context `kind-tiko-security-lab`, namespace `tiko`. All 84 RBAC and
configuration controls passed, all eight live Pod identities have automatic token
mounting disabled, and no projected API tokens or token files were found. The
application health checks and authenticated read requests passed.

Local work can proceed to A3-8. A3-4 still needs publication and integration into
the team's GitOps configuration, confirmation of real human identity/group
mapping, and revalidation on EKS before final team-environment closure.

The reviewable final evidence is [the 2026-12-09 validation record](validation/A3-4-2026-12-09.txt).
Historical evidence links below refer to local snapshots in the ignored
`evidence/` directory; those historical files are not included in Git commits.

The live lab still runs the application deployed before the `feature1` merge at
`1e2e3c3`. It includes the legacy Profile Notification workload. The merged source
removed that workload's manifest and now renders seven workload templates while
retaining eight ServiceAccounts. This validation covers the existing lab and the
identity assignments of the remaining source manifests; it does not certify a
deployment of the new application architecture.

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

Profile Notification remains in the live lab, but its source manifest was removed
upstream. Its unprivileged account is retained for that existing deployment.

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

## Phase 2: workload assignment and Kustomize (2026-11-29)

At the 2026-11-29 implementation stage, all eight workload Pod templates explicitly
set `serviceAccountName` to the account in the table above and
`automountServiceAccountToken: false`. This covered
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

## Phase 2: human permissions (2026-11-29)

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

## Final local validation: 2026-12-09

The final checks were read-only apart from saving local evidence. Authorization
tests used impersonation with the normal groups and asserted the exact response
and exit status. The 84 controls comprise **76 authorization queries** (40 for
ServiceAccounts and 36 for the two human profiles) and **eight ServiceAccount
automount configuration checks**. All passed. Human access was simulated; the
tests do not establish real user authentication or group membership.

All eight live Pods use their expected dedicated account, explicitly disable
automatic token mounting, and have zero projected ServiceAccount token sources
and zero mounts at the conventional Kubernetes API credential directory. No
legacy ServiceAccount token Secret exists in `tiko`; only Secret names and types
were queried for this check. Direct filesystem checks returned `PASS_NO_TOKEN`
with exit 0 in all seven running application containers. The completed bootstrap
Job was inspected through its Pod specification; a completed container cannot be
checked with `exec`.

The three nodes and all seven application Pods are Ready; the bootstrap Job is
complete. Gateway, Queue, Appointment and Profile Notification health endpoints
report `UP`. The frontend returns HTTP 200. Three authenticated read routes through
the frontend and gateway return HTTP 200; four requests without a token return
HTTP 401. Keycloak issued the test's OAuth client token, which was kept in memory
and excluded from evidence. Browser sign-in and appointment/ticket creation were
not exercised.

The existing `cluster-admin` bindings still target `system:masters` and
`kubeadm:cluster-admins`. No such binding applies to the tested Tiko accounts or
human groups. The two namespace Roles and RoleBindings retain the intended
viewer/developer matrix. No RBAC resource was changed during validation.

Restart counts were unchanged from the earlier application check on 2026-12-09.
The earlier frontend DNS failure and gateway startup-probe restart are recorded
as recovery events, not treated as proof of long-term stability.

The post-merge Kustomize build contains 37 resources, including seven remaining
workload templates; every template retains its dedicated account and disabled
token mounting. No new images or manifests were deployed for these checks.

Evidence: [final commands, results, identities, runtime checks and scope](validation/A3-4-2026-12-09.txt).

## Completion and handoff

- [x] Collect baseline and binding evidence.
- [x] Create eight dedicated ServiceAccounts.
- [x] Validate initial ServiceAccount permissions and token settings.
- [x] Assign ServiceAccounts and disable token mounting in the original eight
  workload manifests; preserve assignments in the seven remaining manifests after
  the upstream retirement.
- [x] Create human viewer and developer Roles.
- [x] Create the corresponding namespace RoleBindings.
- [x] Audit existing ClusterRoles and administrator bindings in the kind lab.
- [x] Apply the human RBAC and validate all 12 requested authorization checks.
- [x] Integrate security resources into Kustomize and validate rendered assignments.
- [x] Verify the deployed lab's health and authenticated read paths.
- [x] Inspect actual Pods and running containers for unnecessary API tokens.
- [x] Collect final evidence and update this document.
- [x] Commit the RBAC implementation and preserve it through the `feature1` merge.
- [ ] Publish the current branch and final validation record.
- [ ] Open and merge the RBAC contribution into the GitOps repository/path confirmed with Aya.
- [ ] Verify real human identity/group mapping and repeat the relevant checks on EKS.
- [ ] Reconcile the kind deployment with the new application architecture when that deployment is undertaken.

Recommended handoff status: **Local implementation and validation complete;
GitOps integration and EKS validation pending.** The GitOps destination and Argo
CD source were not established by this local validation. No PR, Git push, Jira
status update, or EKS mutation was performed. These remaining handoff steps do not
block starting the local A3-8 Sealed Secrets task. At this A3-4 checkpoint, Helm
and kubeseal were installed and the controller was not yet present. See
[A3-8 progress](secrets.md) for its subsequent installation and demo validation.
Ingress/browser access remains deferred until the DAST preparation stage.
