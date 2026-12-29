# Tiko

Tiko is a multi-organization queue and appointment platform. An organization (a clinic, an
agency, a counter) signs up, pays, and runs its sites, team and queues. Citizens take a ticket
from a QR code or book an appointment, as a guest or with a Keycloak account.

SafeOps is the DevSecOps project around Tiko: secure CI, container scanning, and a target
deployment on AWS EKS with GitOps (`infra/`).

## Architecture

```text
browser ──► frontend :3000 ──/api──► api-gateway :8888
   │                                    │  verifies the token, asks organization-service
   │                                    │  for the membership, signs the caller context
   │                                    ├── organization-service :8085
   │                                    ├── queue-service :8081
   │                                    ├── appointment-service :8082
   │                                    ├── ticket-service :8089
   │                                    └── user-service :8087
   └──► Keycloak :8080 (realm "tiko")

queue-service ──► estimation-service :8086 (public wait times)
producers (outbox) ──► RabbitMQ ──► notification-service ──► SMTP (Mailpit locally)
organization / queue / appointment ──► PostgreSQL :5432 (one database each, row-level security)
```

- **Keycloak** (realm `tiko`) signs in citizens and staff. Staff accounts are created by
  organization-service (signup, staff invitations).
- **api-gateway** strips every incoming `X-Auth-*` header, verifies the bearer token, resolves the
  caller's organization, role and sites, and forwards them signed (HMAC-SHA256 over the context,
  method, path and time; 30 s validity).
- **Tenant isolation is central**: every service verifies the signature (shared
  `backend/tiko-context` library) and sets the caller's organization, role and sites on each
  database connection; PostgreSQL row-level security (FORCE) filters every query.
- In Docker Compose only the frontend, the gateway, Keycloak and the Mailpit UI are published,
  on `127.0.0.1`. Databases and services stay on an internal network.

More detail:

| Topic | Document |
|---|---|
| Features, billing, payments, API, Keycloak setup | [docs/functional-guide.md](docs/functional-guide.md) |
| Architecture decisions | [docs/DECISIONS.md](docs/DECISIONS.md) |
| CI/CD | [docs/ci-cd.md](docs/ci-cd.md) |
| Database migrations | [docs/migrations.md](docs/migrations.md) |
| Known gaps | [docs/known-gaps.md](docs/known-gaps.md), [docs/GAP_REPORT.md](docs/GAP_REPORT.md) |
| Security policy | [SECURITY.md](SECURITY.md) |
| AWS infrastructure (Terraform) | [infra/terraform/README.md](infra/terraform/README.md) |
| GitOps (Argo CD) | [infra/gitops/README.md](infra/gitops/README.md) |

## Repository layout

| Path | Content |
|---|---|
| `backend/` | Spring Boot services (Maven aggregator `backend/pom.xml`) and the shared `tiko-context` library |
| `frontend/` | React + Vite web app, served by nginx in its image |
| `keycloak/` | `bootstrap.sh`: creates the `tiko` realm and its clients (run by `keycloak-init`) |
| `db/` | PostgreSQL init script: one database and one role per service |
| `infra/terraform/` | Terraform roots for AWS (bootstrap, network, platform, data, edge, security, wazuh) |
| `infra/gitops/` | Desired state of the EKS cluster for Argo CD (apps, platform, observability) |
| `k8s/` | Earlier Kustomize manifests for a local Minikube / kind cluster |
| `scripts/` | Start, smoke test, first SUPER_ADMIN, end-to-end scenario |
| `docs/` | Design notes, decisions, gap reports, test checklists |
| `.github/` | GitHub Actions workflows, Dependabot, CODEOWNERS, PR template |

Each folder of `infra/` has a README describing its scope and status.

## Run locally

Requirements: Docker with Compose v2.

Windows (PowerShell):

```powershell
powershell -ExecutionPolicy Bypass -File scripts\start.ps1
```

Linux, macOS, Git Bash:

```sh
scripts/start.sh
```

The script creates `.env` from `.env.example` (or completes it): missing keys are added and
`replace-with-...` placeholders get random secrets; a value you set is never changed and no
secret is printed. Then it runs `docker compose up -d --build --wait`. Add `-Fresh` / `--fresh`
to delete this stack's containers and data volumes first.

| URL | What |
|---|---|
| http://localhost:3000 | Web app (start at `/signup` to create the first organization) |
| http://localhost:8888 | API gateway |
| http://localhost:8080/admin | Keycloak console (`KC_ADMIN` / `KC_ADMIN_PASSWORD` from `.env`) |
| http://localhost:8025 | Mailpit: e-mails sent by the stack |

Ports come from `.env` (`FRONTEND_PORT`, `GATEWAY_PORT`, `KEYCLOAK_PORT`, `MAILPIT_UI_PORT`).
The system starts empty: no organization, no user, no ticket. `docker-compose.debug.yml`
publishes the internal services for debugging.

Smoke test of the running stack:

```sh
bash scripts/smoke.sh            # on a fresh stack
bash scripts/smoke.sh --not-fresh
```

## Continuous integration

GitHub Actions, workflow [`.github/workflows/ci-dev.yml`](.github/workflows/ci-dev.yml). It runs on
pushes and pull requests to `main` and `develop`, and builds only the modules that changed.

| Stage | Jobs |
|---|---|
| Source checks (parallel) | gitleaks (secrets), Trivy filesystem scan (vulnerabilities, secrets, misconfigurations), SonarCloud backend and frontend with blocking Quality Gate (on push) |
| Build | `tiko-context` installed once, then one Maven build per backend service; frontend typecheck, tests and build |
| Images (on push) | Docker build, Trivy image scan (CRITICAL/HIGH fail), SBOM (Syft, CycloneDX), push to GHCR tagged `<service>-<commit sha>` |

[`.github/workflows/sonar-remediate.yml`](.github/workflows/sonar-remediate.yml) runs after
`ci-dev`: when SonarCloud reports open BLOCKER/CRITICAL issues, it opens a GitHub issue assigned
to Copilot. Dependabot updates Maven, npm, Docker and Actions dependencies weekly.

[`.github/workflows/images-ecr.yml`](.github/workflows/images-ecr.yml) runs after a successful
`ci-dev` on `develop`: it copies the images to ECR and opens the GitOps pull request for production.

Before pushing, install the local secret scan once: see [CONTRIBUTING.md](CONTRIBUTING.md).

## Contributing

Branch naming, commit style and review rules: [CONTRIBUTING.md](CONTRIBUTING.md).
Security issues: [SECURITY.md](SECURITY.md).

## License

See [LICENSE](LICENSE).
