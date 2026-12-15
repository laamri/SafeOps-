# CLOUD-US4 minimal validation fixture

Prepared only; no apply or cluster operation executed. This uses the existing
ESO controller/ClusterSecretStore, EKS Pod Identity and the existing persistent
application container. It is a test fixture, not a replacement application stack.

It adds a one-property ExternalSecret and generated Kubernetes Secret, a tokenless
service account, a network-isolated validation Job and its NetworkPolicy in tiko.
The Job receives TIKO_CONTEXT_KEY only through secretKeyRef. It has no AWS role,
no Kubernetes API token and no need for network access. Only the ESO controller
uses Pod Identity to fetch/decrypt the source. No RDS, broker, SMTP, Stripe, ALB,
Argo CD, application image or extra persistent volume is required by this fixture.

The image is pinned to the existing public Alpine digest. Registry metadata lookup
timed out locally; the digest was verified against the already installed image.
The pinned chart subsequently downloaded successfully. Worker registry access is
checked during the approved test; the cached digest alone does not prove a live pull.

Read-only render:

```powershell
kubectl kustomize infra/gitops/platform/secrets-validation
```

After separately approving EKS/ESO and the fixture, install the existing pinned
ESO chart/controller service account and apply the existing store first. Wait for
its CRDs/Ready status, then the fixture. This README does not authorize those steps.
Use an isolated kubeconfig; do not apply the full prod/eks-demo application overlay.

[verify_eso.py](../../../secrets/verify_eso.py) defaults to an offline plan.
Future `snapshot --confirm-read-verification` emits only persistent metadata;
save that JSON outside Git with UTF-8 encoding. Future `verify --kubeconfig ...
--context ... --baseline ... --confirm-read-verification` checks the intended
TIKO endpoint, store/ExternalSecret readiness, compares AWS/Kubernetes values in
memory and checks the pinned Job, secret reference, completion and fixed log.
It attaches to the waiting Job with non-TTY stdin, supplying the source value
through an in-memory pipe. The Job compares that input with its actual injected
environment and emits only a fixed success marker. No input value is logged or
passed in process arguments. This requires operator `pods/attach` permission;
the Job receives no Kubernetes API token. A fresh Job is needed for each direct
comparison; old logs are not accepted as a repeated comparison. Its five-minute
deadline bounds an abandoned input wait. Do not attach with a TTY or by hand.
It emits booleans/UIDs/version IDs only, with no values or value hashes. An
authorized operator reads the Kubernetes Secret for this comparison; the Job
itself gets no Secret API permission. Do not substitute raw `kubectl get secret`
output or environment dumps for the verifier.

After an **approved** temporary-cluster teardown, run the metadata snapshot with
the prior baseline: key ID, all six ARNs and all version IDs must match. After
approved reconstruction reinstall the same temporary ESO release/store/fixture,
run the proof again and record a new Kubernetes Secret UID and the unchanged AWS
version. No secret value needs to be saved between the two cycles.

Cleanup must be separately approved and select only the named fixture Job,
ExternalSecret/generated Secret, service account and NetworkPolicy. **Do not use
`kubectl delete -k` on this directory: it includes the shared tiko Namespace.**
Never delete that namespace as fixture cleanup. Uninstall the temporary ESO release
before reviewed platform/network teardown. Never touch the secrets/bootstrap/
security roots, persistent key or six source objects.

This proves only dedicated validation-pod injection. It does not prove runtime
key presence in the nine actual TIKO microservices. Keep that final CLOUD-US4
check open until the service owners provide their actual workloads/images; do
not deploy RDS or a whole application merely to make the proxy proof look complete.

See the [delivery and acceptance handoff](../../../../docs/cloud-us4-handoff.md).
