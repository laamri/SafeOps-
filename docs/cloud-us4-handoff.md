# CLOUD-US4 delivery and acceptance handoff

This story manages secrets securely in the existing TIKO infrastructure. It does
not deliver RDS, the full application, Stripe, SES delivery or an external broker.
Keep those integrations disabled in the dedicated `eks-demo` overlay.

## Ownership and current checkpoint

The independent persistent `secrets` state owns one KMS key/alias and six AWS
containers. Containers were created empty; application/SES were subsequently
initialized outside Terraform. Do not initialize them again. The four database
containers remain empty for the separately authorized database setup Job.

The network-only approved deployment completed with 30 additions and no changes
or deletions. Persistent state bytes/version and resource/version metadata were
unchanged. A complete one-worker EKS plan is prepared; its deployment and runtime
validation are deferred to the team's shared deployment; the owner superseded
the separate EKS deployment strategy. No more provisioning is authorized for this
delivery. Operational IDs, saved plans, state,
private logs and approval records stay outside the publication candidate.

ESO synchronization, IAM/runtime evidence and EKS reconstruction are **pending**.
Static bindings or a successful dedicated probe do not complete the actual nine
service runtime criterion. See the [architecture decision](adr/cloud-us4-external-secrets.md)
for the axis 5 confirmation still required.

## Secret contract

There are 35 JSON properties across six AWS containers and 19 explicit
ExternalSecret mappings. `DB_HOST` (the RDS address) is mapped; `RABBITMQ_USER` is not,
the broker user is fixed to `tiko` in the manifests. Values are not listed here.

| Source | Properties and initialization | Consumers |
| --- | --- | --- |
| application | `TIKO_CONTEXT_KEY`, `KC_ADMIN_PASSWORD`, `PROVIDER_CLIENT_SECRET`, `PLATFORM_CLIENT_SECRET`: generated 256-bit values; `KC_ADMIN`: bootstrap username | Nine backends; Keycloak bootstrap; gateway and organization OIDC clients |
| application | `RABBITMQ_USER`, `RABBITMQ_PASSWORD`: matching in-cluster username and generated password in demo | Broker and message-consuming services (`RABBITMQ_USER` checked by the initializer, not mapped) |
| application | `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`: optional integration values, empty when disabled | Payment integration; deferred |
| ses | `TIKO_SMTP_USER`, `TIKO_SMTP_PASSWORD`: optional administrator-supplied SMTP credentials, empty when disabled | Email and identity mail integration; deferred |
| each of platform/queue/appointments/keycloak DB objects | `engine` (`postgres`), `host` (endpoint), `port` (JSON number), `dbname`, `username`, `password` | Respective database consumers and setup Job |

The initializer uses temporary `tiko` login authentication and a cryptographically
secure random generator; it retains valid existing data and stops on malformed
or mode-incompatible data. It never imports local `.env` credentials. DB setup
generates a password only for a confirmed versionless container, reuses existing
passwords and refreshes changed endpoint metadata. DB setup remains outside the
minimal infrastructure validation. Its private tmpfs handoff is distinct from
the initializer, which writes no plaintext value files.

## Minimal validation and persistence test

Run these later in the shared EKS environment, without creating a separate test
cluster now. Standard activation is documented in the
[team deployment guide](cloud-us4-deploy.md).

1. Apply only individually approved network/platform plans. Use one worker and
   EKS Pod Identity; do not run the full session script for this test.
2. Install the existing pinned ESO release only, then ClusterSecretStore and the
   one-property fixture. Do not apply the GitOps root merely to obtain ESO: it
   also installs Argo CD.
3. Verify Ready conditions, exact AWS/Kubernetes equality and direct injected-pod
   equality in memory. The one-shot Job receives the expected value over non-TTY
   stdin and emits only a fixed marker. The verifier needs operator `pods/attach`
   permission; the pod has neither a Kubernetes token nor an AWS role/network access.
4. Verify the controller's Pod Identity association and effective role policies;
   test a synthetic out-of-scope read denial and separately label IAM simulator
   evidence for writes/deletes and wrong-key/context denials. Never exercise
   mutating APIs as negative tests or read another team's real secret.
5. Approve scoped ESO/fixture cleanup and platform-only teardown. Keep the VPC
   during reconstruction. Record unchanged persistent key/ARN/version metadata,
   then approve a new platform plan, recreate ESO/fixture and prove synchronization
   and injection again. Record actual EKS absence and a new Kubernetes Secret UID.
6. Review/approve final platform and network cleanup, including NAT/EIP leftovers.
   Never destroy persistent roots or the shared namespace as fixture cleanup.

The [fixture guide](../infra/gitops/platform/secrets-validation/README.md) explains
the operator sequence. Initialization and offline successful checks are not
repeated unless relevant source changes. Live results must be recorded separately;
this handoff does not substitute for them.

## Nine-service owner coordination

The following is a handoff proposal, not a message already sent or an assignment
already accepted. Service owners should provide an approved image digest,
existing deployment/entrypoint and a value-free process-level presence check for
their service. Coordinate one authorized test window with the infrastructure
owner. Do not dump environments, override actual entrypoints or create nine
surrogate pods and claim that as application runtime proof.

| Services | Proposed coordination |
| --- | --- |
| api-gateway, organization-service | Identity/platform service owners |
| queue-service, appointment-service, ticket-service | Scheduling/queue service owners |
| user-service, onboarding-service | User/onboarding service owners |
| notification-service, estimation-service | Notification/estimation service owners |

For each, record service/image identity, actual process key presence and matching
Secret reference, with no value or value hash. If a genuine dependency prevents
the check, report that specific blocker and obtain a scoped test approval; do
not expand this story into the full functional deployment. Frontend, Keycloak,
config server and service registry are not substituted for these nine backends.

## Team integration

The existing develop frontend references `sa-frontend` without a definition in
its bundle; coordinate that existing AXE5/application dependency separately before
full application rollout. CLOUD-US4 supplies the required Keycloak credential
and hostname wiring and its account, without importing the full RBAC/backend
branch history. The working security branch retains its other identities and
permissions. This is not a reason to deploy the whole application for this story.

Do not publish all history of the current security branch as CLOUD-US4. The clean
candidate should start from latest `develop` and apply only this story's changes,
preserving current backend/CI and separate AXE5 work. Keep private plans, states,
logs, operational validation reports and credentials out of the candidate.

Integrate persistent ownership, disposable-root removals/remote references,
session preflight and CI ownership guard together before allowing data/session
deployment. Old checkouts can still be dangerous despite a new local guard.
Confirm the old data state is empty or perform an independently reviewed migration;
never reset, delete or reimport live state to resolve a merge. No data/session
deployment is part of the minimal validation.
