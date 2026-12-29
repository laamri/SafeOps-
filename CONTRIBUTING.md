# Contributing to SafeOps / Tiko

Team of five. Every change goes through a pull request, is linked to a Jira ticket, and is
reviewed by the owner of the folder it touches.

## 1. One-time setup

```sh
pip install pre-commit      # or: pipx install pre-commit
pre-commit install          # runs gitleaks on every commit
```

The hook uses the repository's `.gitleaks.toml`. If it blocks a commit, remove the secret from
the change; do not bypass the hook. A secret that was already committed must be rotated, not
only deleted.

## 2. Branches

- Name: `CYBER-<number>-<short-title>`, lower case, words separated by `-`.
  Example: `CYBER-624-terraform-destroy-test`.
- One branch per Jira ticket. Start it from the default branch (`develop`), unless
  your ticket says otherwise.
- Keep branches short-lived; rebase or merge the base branch before asking for review.
- Never force-push a shared branch, never push directly to `main` or `develop`.

## 3. Commits

Format, in English, imperative mood:

```text
<type>: <short summary, 72 characters max>

<optional body: why, not how>

Refs: CYBER-<number>
```

| type | use for |
|---|---|
| `feat` | a new feature |
| `fix` | a bug fix |
| `docs` | documentation only |
| `chore` | repository maintenance, tooling |
| `ci` | GitHub Actions workflows |
| `infra` | Terraform or GitOps manifests |
| `refactor` | code change with no behaviour change |
| `test` | tests only |
| `security` | a security fix or hardening |

Small commits that each do one thing. No generated files (`target/`, `node_modules/`, `dist/`,
`*.tfstate`, IDE folders).

## 4. Pull requests

- Open the PR with the template; fill in the Jira key `CYBER-xxx`, what changed and how it was
  tested.
- **Review**: the owner of each changed folder approves (see
  [.github/CODEOWNERS](.github/CODEOWNERS)). A folder without an owner needs one approval from
  any other team member. You do not approve your own PR.
- **CI must be green** (`ci-dev`: gitleaks, Trivy, SonarCloud Quality Gate, builds).
- Keep a PR focused: one ticket, ideally under 400 changed lines.
- Squash or rebase merge, then delete the branch.

## 5. Rules that are never broken

- No secret value in Git: not in code, `.env`, Terraform, manifests or CI files. Use `.env`
  (git-ignored) locally and AWS Secrets Manager in the cloud.
- Never edit a Flyway migration once it is merged; add a new `V<n>__<description>.sql`.
- Never commit `*.tfstate` or `*.tfvars`. Only one pipeline or one person runs `terraform apply`.
- Security issues: follow [SECURITY.md](SECURITY.md), not a public issue.
