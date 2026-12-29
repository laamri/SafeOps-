# CI/CD pipelines

The repository includes both `.github/workflows/ci.yml` and `cd.yml` for GitHub Actions and
`.gitlab-ci.yml` for GitLab. Both verify the Java services and frontend, build every runtime
image, scan images with Trivy, validate rendered Kustomize manifests, and deploy a local kind
smoke environment. Deployments to a real cluster are gated by a manual production approval.

| Concern | GitHub Actions | GitLab CI |
|---|---|---|
| Pull requests / merge requests and feature branches | CI workflow runs Maven `verify`, frontend `npm ci` / typecheck / build, Docker builds and scans, kubeconform, and kind smoke. | `test`, `build`, and `scan` stages run for merge requests and branch pipelines; the kind smoke and manifests validation are part of `scan`. |
| Backend parallelism | Matrix: `api-gateway`, `queue-service`, `appointment-service`, `profile-notification-service`, `staff-admin`. | `parallel:matrix` over the same Maven modules. |
| Frontend | Node 22, npm cache, typecheck, production build. | Node 22, npm cache, typecheck, production build. |
| Container build and cache | Buildx builds every backend image (including the internal `staff-admin`) and the frontend without publishing on CI; GitHub Actions cache stores Maven, npm, and BuildKit layers. | Docker Buildx builds the same images; Maven, npm, and local BuildKit caches are cached by ref/service. |
| Image scanning | Trivy scans locally built images for unfixed CRITICAL/HIGH OS and library vulnerabilities. | Trivy scans locally built images for unfixed CRITICAL/HIGH OS and library vulnerabilities. |
| Kubernetes verification | `kubectl kustomize` output is checked with kubeconform; a kind job builds/loads images, applies manifests with ephemeral test credentials, waits for bootstrap and Deployments. | Equivalent kubeconform and kind smoke jobs in the `scan` stage. |
| `develop` | After the CI workflow succeeds, CD publishes `dev-<sha>` image tags. | Build stage pushes `dev-<sha>` to the GitLab Container Registry. |
| `main` | After the CI workflow succeeds, CD publishes `<sha>` and `latest`, then waits for approval in the GitHub `production` Environment before rollout. | Build stage pushes `<sha>` and `latest`; the `deploy-production` job is manual and uses the protected `production` environment. |
| Manual publishing/deployment | `workflow_dispatch` builds/publishes the selected ref; production deployment runs only when dispatched on `main`. | Pushes to `main` expose the manual production deployment job. |

## Required GitHub settings

- Enable package write permission for the Actions `GITHUB_TOKEN` at repository/org level.
- Create the `production` Environment and configure required reviewers to enforce the approval
  gate. Configure `KUBECONFIG_B64` (base64-encoded kubeconfig), `GHCR_PULL_USERNAME`, and
  `GHCR_PULL_TOKEN` as Environment secrets. The pull token needs `read:packages`.
- Set the `VITE_KEYCLOAK_URL` repository variable to the browser-visible Keycloak URL used by
  the target environment. The default is for local development and is not suitable for a
  production frontend build.
- Provision namespace `tiko`, its non-placeholder `tiko-secrets` Secret, ingress, storage,
  database, and service configuration before enabling production image rollout. The workflow
  updates deployment image tags; it does not provision cluster infrastructure or application
  credentials.

## Required GitLab settings

- Use a Docker-capable runner that permits Docker-in-Docker (privileged service support).
- Configure masked/protected variables `KUBECONFIG` (File type), `REGISTRY_PULL_USER`, and
  `REGISTRY_PULL_TOKEN` with read access to the project Container Registry.
- Set the `VITE_KEYCLOAK_URL` CI/CD variable to the browser-visible Keycloak URL for the
  target environment. The default local URL is not suitable for a production frontend build.
- Protect the `production` environment/branch and configure the required approval rules in
  GitLab. The deployment job is manual and runs only on `main`.
- Provision the cluster and its non-placeholder `tiko-secrets` Secret before deploying. The
  job updates images only.
- Build images bake the Vite Keycloak URL into frontend assets. Configure the GitHub variable or
  GitLab CI/CD variable before publishing deployable images.

Deploy jobs replace the pod `imagePullSecrets` value with a namespaced `registry-pull` Secret and
roll the five deployments to the SHA-tagged registry images. Keep registry pull credentials
read-only and scoped to the target project/package.

`staff-admin` is built and scanned like the other backend images but has no Kubernetes manifest
yet, so the kind smoke test and the deploy jobs do not include it; it runs in docker compose only.

## Playwright artifacts and credentials

The E2E job uploads `e2e/playwright-report` and `e2e/test-results` on every run. Playwright
traces are disabled (`trace: 'off'`): a trace stores request headers, including
`Authorization: Bearer …`, and the Keycloak token response body. Videos are disabled
(`video: 'off'`) because the failure screenshot already shows the failing page. No HAR is
recorded. Screenshots remain `only-on-failure`; they show rendered pages only, and the app never
renders a bearer token.

Before uploading, the job scans both artifact directories and fails if any file contains a
bearer value or a JWT. The HTML report embeds test source, so the check matches actual values
(`Authorization: Bearer <20+ chars>` or a three-part `eyJ…` JWT), not the literal helper code.
Run the same check locally after `bash e2e/run.sh`:

```sh
grep -ralE 'Authorization: Bearer [A-Za-z0-9._~+/-]{20,}|eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}' \
  e2e/playwright-report e2e/test-results || echo "no credentials in artifacts"
```

## Images in ECR and GitOps pull requests (CYBER-629)

`.github/workflows/images-ecr.yml` runs after each successful `ci-dev` run on `develop` (push or manual run):

1. For each image of the prod overlay, it looks for `ghcr.io/<owner>/safeops:<image>-<commit>`. An image that
   `ci-dev` did not build for this commit is skipped.
2. It copies the image unchanged into the permanent ECR repository `tiko/<image>`, tag `<commit>` (40 characters).
   Same manifest and digest: the image deployed is the one Trivy scanned. ECR tags are immutable, so an image already
   there is left as it is.
3. It opens a pull request to `develop` that changes only the `newTag` lines of those images in
   `infra/gitops/apps/tiko/overlays/prod/kustomization.yaml` (`.github/scripts/set_image_tags.py`). Argo CD deploys
   the new versions once the pull request is merged.

The registry address contains the account id: the workflow masks it in the logs and never writes it in Git; Argo CD
adds it (`infra/terraform/gitops/applications.tf`). `config-service` and `eureka-server` have no Deployment in the
overlay, so they are not copied.

To fill ECR the first time, run `ci-dev` manually on `develop` with every service and the frontend; `images-ecr` then
follows. To promote a commit again, run `images-ecr` manually with its full commit id.

Needed:

- The ECR repositories of `infra/terraform/bootstrap` (applied), and the secrets `AWS_ACCESS_KEY_ID` and
  `AWS_SECRET_ACCESS_KEY` of the CI user (`docs/aws-setup.md`, A2-4).
- Settings > Actions > General: "Allow GitHub Actions to create and approve pull requests".
- Optional secret `GITOPS_TOKEN` (fine-grained token, Contents and Pull requests write on this repository only).
  Without it, the pull request is opened with the default token and GitHub runs no workflow on it, so the required
  checks of `develop` never report.

Test of the tag script: `python -m unittest discover -s .github/scripts -p "test_*.py"`.
