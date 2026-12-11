# Security Policy

## Supported Versions

Security patches and dependency updates are actively maintained on the current **v2 multi-tenant release line** (`main` / `tiko-v2`). Earlier prototype branches (`v1` / initial MVP) are deprecated and no longer receive security updates.

| Version / Branch | Supported          | Notes |
| ---------------- | ------------------ | ----- |
| `2.x` (`main` / `tiko-v2`) | :white_check_mark: | Active development & security fixes (Spring Boot 4.x, Keycloak 26.x, Postgres RLS) |
| `1.x` (`tiko-mvp`) | :x: | Legacy prototype; superseded by `2.x` |

## Architecture & Security Boundaries

When auditing or testing **SafeOps / Tiko**, please note our core security invariants:
- **Multi-Tenant Isolation:** PostgreSQL Row-Level Security (`organization_id` / `site_id`) and signed gateway caller context headers (`X-Tenant-*`) isolate tenant data across `platform-service`, `appointment-service`, and `queue-service`.
- **Identity & Access Management:** Organization provisioning, OIDC/OAuth2 flows, and role enforcement (`SUPER_ADMIN`, `ORG_ADMIN`, `STAFF`, `SUPPORT`) are managed via Keycloak and `onboarding-service` / `platform-service`.
- **Automated Scanning:** Container images, Maven/npm dependencies, and GitHub Actions workflows are continuously monitored via Trivy and Dependabot.

## Reporting a Vulnerability

**Please do not report security vulnerabilities through public GitHub issues, discussions, or pull requests.**

### How to Report
1. **GitHub Private Vulnerability Reporting (Preferred):** Navigate to the **Security** tab of [`laamri/SafeOps-`](https://github.com/laamri/SafeOps-/security/advisories/new) and click **Report a vulnerability** to open a private security advisory.
2. **Direct Contact:** If private advisories are unavailable, contact the maintainers directly (`@QuantumByte2007`, `@hiba05555`, `@laamri`) with `[SECURITY] SafeOps` in the subject line.

### What to Include
- Affected microservice or component (e.g., `api-gateway`, `platform-service`, `onboarding-service`, `appointment-service`, `queue-service`, or `frontend`).
- Step-by-step reproduction instructions, proof-of-concept request/payload, or affected commit hash.
- Potential security impact (e.g., cross-tenant data leakage, JWT/header spoofing, privilege escalation, SSRF/XSS).

### Response Timeline & Disclosure Process
- **Acknowledgment:** Within **48 hours** of submission.
- **Initial Triage & Severity Assessment:** Within **5 business days**, confirming whether the report is accepted and outlining the remediation plan.
- **Remediation & Patching:** Critical vulnerabilities (such as cross-tenant isolation bypasses or authentication flaws) are prioritized for immediate patching on `main`.
- **Coordinated Disclosure:** Please allow us reasonable time to deploy and verify a fix before disclosing details publicly. Credit will be given in the security advisory release notes unless you prefer to remain anonymous.
