# CLOUD-US4 delivery status

Implementation is submitted for team Git review. Real EKS validation is deferred
to the team's shared deployment; no separate EKS session is authorized. Git
publication is approved by the owner; merging remains a separate team decision.

## Acceptance criteria and evidence

| Requirement | Status | Evidence / remaining step |
| --- | --- | --- |
| KMS encryption, rotation, six initially empty containers | **Implemented; Validated on AWS** | Eight persistent resources deployed and verified. Application/SES initialized later outside Terraform; four DB containers remain empty |
| Independent persistent S3 state; no duplicate data ownership | **Implemented; Validated locally; Validated on AWS** | Separate state key, destroy guards, metadata-only references, retaining migration blocks and session/CI gates; persistent state unchanged during network deployment |
| Normal teardown retains source secrets | **Implemented; Validated locally; Awaiting runtime verification** | Persistent roots excluded and legacy ownership rejected; EKS teardown/rebuild proof remains deferred |
| ESO/store installed through standard deployment | **Implemented; Validated locally; Awaiting runtime verification** | Helm chart, Pod Identity, CRD/store readiness waits and explicit session invocation |
| Required application/database properties synchronize | **Implemented; Validated locally; Awaiting runtime verification** | Thirty-five JSON properties, nineteen mappings and synchronization wait after DB setup |
| TIKO_CONTEXT_KEY reaches nine backends | **Implemented; Validated locally; Awaiting runtime verification** | Nine actual Deployment secretKeyRef bindings; actual process evidence still required |
| Database Job initializes missing credentials and reuses passwords | **Implemented; Validated locally; Awaiting runtime verification** | Existing isolated fixture covers generation, retaining retry, endpoint changes and malformed/denied data; shared RDS execution deferred |
| Temporary identity and least-privilege access | **Implemented; Validated locally; Awaiting runtime verification** | Exact ESO ARN/key/context policy; bootstrap trust restricted to cluster/namespace/service account and five permitted secret contexts |
| No competing Sealed Secrets owner | **Implemented; Validated locally** | No plaintext Secret/SealedSecret in cloud application render; startup rejects competing ownership |
| ESO versus Sealed Secrets with axis 5 | **Implemented proposal; confirmation pending** | [Decision record](adr/cloud-us4-external-secrets.md); team confirmation is not claimed |

There is no outstanding local technical blocker. Runtime proof is intentionally
deferred and Git publication does not establish runtime acceptance. Mocked tests or a surrogate pod
must not be presented as full runtime acceptance.

## Focused verification

- Terraform formatting/validation passed for secrets, data, platform and GitOps.
- Fifteen manifest/session checks passed, including startup/teardown ordering,
  readiness failures, initialization preconditions and conflicting owners.
- Seven data Terraform mock tests and one GitOps mock test passed after related
  IAM/authentication/chart changes. Earlier unchanged suites were retained.
- Eight minimal-fixture/verifier tests passed after direct non-TTY pod comparison.
  No initializer was executed again.
- The actual ESO chart renders with Terraform's flags, including both push
  controllers disabled. Production, demo, DB setup, store and minimal fixture
  pass Kubernetes v1.36 and ESO v2.15.0 schema validation.
- The candidate is reviewed against latest develop and scanned for secrets;
  private operational reports, states, plans and credentials are excluded.

The read-only AWS recheck confirmed unchanged persistent state S3 version,
Enabled rotating key, one unchanged current application/SES version each, four
versionless DB objects and no TIKO EKS cluster. No values were read or written.

## Changes and handover

The change covers persistent ownership, migration/session guards, ESO IAM/Helm
and store configuration, mappings, existing isolated demo/security hardening,
secure initialization, retaining DB setup, minimal proof tooling, focused tests
and the CI ownership gate. Helm/Kubernetes now use exec authentication rather
than persisting an EKS token data source. Startup automatically waits for CRDs,
store, DB setup and application synchronization. Separate backend/CI/AXE5 history
is excluded from the publication candidate and preserved locally.

Use the [team deployment guide](cloud-us4-deploy.md),
[secret contract and owner checklist](cloud-us4-handoff.md), and
[decision proposal](adr/cloud-us4-external-secrets.md). Complete ESO/IAM,
in-memory synchronization/injection and reconstruction proof in shared EKS, then
obtain process-level evidence from nine service owners. Stripe, SMTP delivery
and external messaging remain separate stories.

The clean develop-based review also flags an existing frontend dependency:
its Deployment references `sa-frontend`, which develop does not define in that
bundle. The separate AXE5 identity work supplies it; that history is intentionally
not pulled into this PR. This blocks claiming a complete application rollout,
not the infrastructure/ESO implementation. Keep it with the application/security
owners. Required Keycloak credential/hostname corrections and its own account
are included because they are direct dependencies of this story's mappings.

## Existing network

The earlier approved network apply completed before the strategy changed:
**30 additions, zero changes/deletions** in the existing root/state. The VPC,
six subnets and one NAT/EIP remain available for team reuse. No EKS, EC2 worker
or RDS was deployed; persistent resources were unchanged. NAT/EIP continue to
cost about $0.051/hour plus traffic. Agree reuse or separately approve scoped
cleanup; nothing was destroyed automatically.
