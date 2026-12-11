# Gap analysis (Phase 0, read-only)

Date: 2026-11-19. Branch inspected: `wip/step19-weekly-hours-unverified` at `84b390b`.
No builds, tests, Docker, or runtime token inspection. Facts are tagged VERIFIED (file or git command) or NOT VERIFIED.

## Git state (B3)

VERIFIED `git status` / `git log` / `git branch -a`:

- HEAD is `wip/step19-weekly-hours-unverified`, **ahead 1** of `origin/wip/step19-weekly-hours-unverified`.
- The extra commit is `84b390b` `feat(frontend): remove floating prototype hub button`. The prototype-button removal is **committed locally**, not an unstaged edit. Push was not done.
- Untracked only: `.vscode/`, `docs/analysis-landing-and-onboarding.md`, `docs/manual-test-checklist.md`.
- No tracked file is modified. Phase 0 adds only `docs/gap-analysis.md` and `docs/DECISIONS.md`. It does not overwrite the untracked files.
- Remote: `origin` = `https://github.com/laamri/SafeOps-.git`. `origin/HEAD` -> `origin/feature1`.
- Local branches also present: `feature1`, `feature/slice1-tenant-integrity`, `feature/slice2-schema-admin-e2e`.

B3 is **not** raised for Phase 0. Phase 1 must still avoid editing the three untracked paths.

## 1. Keycloak

| Fact | Tag | Evidence |
|---|---|---|
| Image `quay.io/keycloak/keycloak:26.7.5`, command `start-dev` | VERIFIED | `docker-compose.yml:8-9` |
| Realm name `tiko`, registration on, email login, reset password, brute force, access token 300s | VERIFIED | `keycloak/bootstrap.sh:206-214` |
| Realm roles: `client` (also in `default-roles-tiko`), `agent`, `admin`. No `manager`, no `SUPER_ADMIN`, no `END_CLIENT` | VERIFIED | `keycloak/bootstrap.sh:217-221` |
| Clients: public `frontend` (code+PKCE S256, no direct grants); confidential `tiko-backend` and `tiko-staff-admin` (service accounts only) | VERIFIED | `keycloak/bootstrap.sh:225-290` |
| Audience mapper `tiko-api` on `frontend` and `tiko-backend` only (not on `tiko-staff-admin`) | VERIFIED | `keycloak/bootstrap.sh:93-105`, `302-304` |
| Group mapper `groups`, full path, access token only, on `frontend` only | VERIFIED | `keycloak/bootstrap.sh:107-125`, `311-312` |
| Groups created today: `/tenants/clinic`, `/tenants/agency`. Created by bootstrap, not per signup | VERIFIED | `keycloak/bootstrap.sh:307-309` |
| Test users: `client`, `agent`, `admin` (+ agent role), `agent-agency`, `agent-nosite`. Passwords from env names only | VERIFIED | `keycloak/bootstrap.sh:314-326` |
| staff-admin service account roles: `view-users`, `manage-users`, `view-realm` on `realm-management` | VERIFIED | `keycloak/bootstrap.sh:291-300` |
| Gateway expects issuer realm `tiko`, algorithms `RS256`, token type `Bearer`, audience `tiko-api` | VERIFIED | `backend/api-gateway/src/main/resources/application.properties:20-27`; algorithm whitelist `JwtValidator.java:46-52`; signature `SHA256withRSA` `JwtUtil.java:102` |
| Access-token claims the code reads: `sub`, `preferred_username`, `email`, `azp`, `realm_access.roles`, `resource_access`, `groups`, `exp`, `iss`, `aud`, `typ`, `nbf`, `iat` | VERIFIED as **parsed fields**, not as a captured live token | `AuthenticatedUser.java:34-78` |
| A live access token was not decoded in this inspection | NOT VERIFIED | no runtime |
| Group creation at invite time: staff-admin **joins an existing** `/tenants/{site}` group. It does not create the group. Unknown site -> 404 | VERIFIED | `KeycloakAdminClient.java:244-250`, `273-287` |
| staff-admin reads only flat groups `/tenants/{site}` (no second slash). Nested `/tenants/{org}/sites/{site}` is ignored there | VERIFIED | `StaffController.java:123-131` |
| Gateway **does** parse both shapes into `orgIds` and `siteIds` | VERIFIED | `AuthenticatedUser.java:51-66` |
| First SUPER_ADMIN by hand: no such role or bootstrap user exists | VERIFIED absence | `bootstrap.sh` roles block |

## 2. Where "site" is the tenant

Today an establishment id, `organization_id`, and the Keycloak group segment are the same string (`clinic` or `agency`).

| Place | What it stores / checks | Evidence |
|---|---|---|
| `establishment.organization_id` | Set to the establishment id in `DemoData` (`"clinic"`, `"agency"`). Entity defaults null org id to `id` | `DemoData.java:34-39`; `Establishment.java:50-52`; column `V1__baseline.sql:16` |
| `ticket.organization_id` | Copied from the establishment | `Ticket.java` (constructor uses establishment org); index `V1__baseline.sql:54` |
| `service_queue` | No `organization_id`. Scoped only by `establishment_id` | `V1__baseline.sql:20-31` |
| `weekly_hours` | Scoped by `establishment_id` only | `V2__establishment_weekly_hours.sql:6-18` |
| `appointment.organization_id` | Assigned **equal to `establishmentId`** | `Appointment.java:58`; allowlist `application.properties:19` |
| Appointment allowlist | `tiko.organizations=clinic,agency` is the only org config in the repo | `appointment-service/.../application.properties:18-19`; `AppointmentService.java:27-33` |
| Gateway headers | `X-Auth-Org-Ids` and `X-Auth-Site-Ids` both filled from groups. Slice 1 comment: org and site are the same id | `AuthenticatedRequest.java:32-33`; `AuthenticatedUser.java:57-60` |
| queue-service | Reads **site ids only**. `requireSite(establishment.getOrganizationId())` | `CurrentUserResolver.java:48-53`; `QueueService.java:83`, `275-276` |
| appointment-service | Same site check; clients may book any allowlisted id | `AppointmentService.java:36-40`, `85-94` |
| profile-notification-service | Subject only. No site, no org | `CurrentUser.java` (profile); `CurrentUserResolver.java:19-21` |
| staff-admin | Path `{site}` must be in the token groups. JWT validated in-process. Ignores `X-Auth-*` | `docs/staff-admin.md:29-32`; `StaffController.java:103-109` |
| Frontend | `readSites()` from `groups`; tenant switch lists those ids | `frontend/src/auth.tsx:47-56`; `App.tsx` tenant switch (~line 179) |
| Tests / e2e | Hard-coded clinic vs agency | `QueueTenantTest.java`, `AppointmentTenantTest.java`, `e2e/tests/isolation.spec.ts:5-20` |
| Keycloak | Groups `/tenants/clinic` and `/tenants/agency` | `bootstrap.sh:307-309` |

There is **no** `organization` table, no `site` table separate from `establishment`, no `membership` table. VERIFIED by migration file list (three V1 baselines + one V2).

## 3. Isolation today, and what a two-level model breaks

```
Browser --Bearer--> api-gateway
                      | strip client X-Auth-*
                      | set X-Auth-* from token
                      v
        queue-service / appointment-service / profile-service
                      trust headers (no port published; backend network is internal)
        staff-admin validates the JWT itself and ignores X-Auth-*
```

VERIFIED: strip/replace in `AuthenticatedRequest.java:16-23` and `JwtAuthenticationFilter.java:59-69`. Compose: queue/appointment/profile/staff-admin have no `ports:`; gateway and frontend do (`docker-compose.yml:208-209`, `241-242`). Backend network `internal: true` (`docker-compose.yml:272-274`).

What is enforced:

- Staff counter / queue admin / appointment staff ops: caller's site set must contain the establishment's `organization_id` (which equals the establishment id).
- Cross-site staff tests exist (section 8).
- Clients are **not** isolated: any authenticated client can take a ticket in any establishment and book any allowlisted establishment (`QueueTenantTest` `clientsStillTakeTicketsInAnyEstablishment`; `AppointmentService.create` checks the allowlist, not membership).
- "My tickets" / "my appointments" filter by `owner_subject` only, globally (`QueueService.java:203-205`).
- Profile preferences key is the Keycloak subject, global (`V1` profile `subject` PK).

What must change for Organization -> Sites:

1. Stop using `organization_id` as the site key. `requireSite(getOrganizationId())` would then authorize the whole org, or authorize nobody, depending on which id is passed.
2. Services must read org and site as different claims. queue/appointment resolvers currently drop `X-Auth-Org-Ids`.
3. staff-admin's flat group parser (`StaffController.java:129`) will not see `/tenants/{org}/sites/{site}`.
4. There is no single query choke point. Each method calls `requireSite` by hand. A forgotten call is a leak. Profile service has no equivalent at all.
5. No cross-database foreign key (three databases in `db/init.sh`). `organization_id` in queue and appointments cannot reference a tenant table.
6. Suspension is local to queue-service `establishment.active`. appointment-service does not read it (`docs/known-gaps.md:1-11`; test `@Disabled` `AppointmentServiceTest.java:119-125`).

Two-level risks:

- An admin of org X with site A in the token must not read site B. Today "admin" is not a bypass (`CurrentUser.java:39-42`), which is good, but an org-wide admin (R7) needs an explicit all-sites membership, not a skipped check.
- A body or path `siteId` / `establishmentId` is attacker-controlled. staff-admin checks the path against the token. queue create-establishment checks `requireSite(request.id())` (`QueueService.java:70`) — the id in the body must already be one of the caller's sites, so a client cannot invent a site. That rule must stay, and org id must never be taken from the body (D14).
- Forged `X-Auth-*` are stripped at the gateway. They are **accepted** by queue/appointment/profile if those ports are ever published. staff-admin tests forged headers (`StaffAuthorizationTest`). queue/appointment controller tests **send** forged headers on purpose (unit tests, no JWT).
- Same Keycloak user in two orgs: `myTickets` and the appointment unique index `(owner_subject, starts_at)` (`V1` appointments line 22) mix or collide across orgs.
- Public unauthenticated tickets (R10) do not exist. `takeTicket` requires `CurrentUser` (`QueueService.java:186`).

## 4. What can be removed, and who depends on it

| Item | Safe to remove? | Dependents |
|---|---|---|
| `queue-service` `DemoData` (clinic + agency + 2 queues each) | Only together with test/e2e rewrite. Fresh boot today is **not** empty | `DemoData.java:34-44`. E2E expects "Clinique Al Amal" / "Agence Guéliz" (`isolation.spec.ts`). Unit tests build their own establishments in memory or H2; many still use ids `clinic`/`agency` but not the runner |
| `appointment-service` `DemoData` (3 demo appointments) | Same. Conflicts with R14 | `DemoData.java:33-38` |
| `tiko.organizations=clinic,agency` | Remove when establishments come from data, not an allowlist | `AppointmentService.java:27-33`; `AppointmentTenantTest` unknown-establishment cases |
| Keycloak users client/agent/admin/agent-agency/agent-nosite | E2E and manual login depend on them. R14 says test users must not ship in a real profile. Keep them out of production bootstrap; e2e must create users or stay on a test-only bootstrap flag | `bootstrap.sh:314-326`; `e2e/tests/helpers/users.ts` (not re-read line by line; specs import `users`) |
| Groups `/tenants/clinic` and `/tenants/agency` | Same as test users | bootstrap + staff-admin `groupId()` |
| Landing fakes | UI only, no API dependency | `App.tsx:15-17` provider list; `:58` AvatarStack; `:63` "2 340 tickets"; `:68` "File active 14"; `:69` Offre 1/2/3; `:182` chart 37 / +12%; `:350` `showMockAdminPages=false` hides some mocks but the landing fakes are **not** behind that flag |
| Dead links | `/tenant` and `/login` | `App.tsx:68-70` "Demander une démo", "Parlons-en"; `:63` "Créer un compte" -> `/login` which calls Keycloak register only for `/register` (`auth.tsx:98`). "Créer un compte" does **not** create an organization. VERIFIED |
| Mobile menu | Button has no `onClick` | `App.tsx:61` `aria-label="Ouvrir menu"` |
| `showMockAdminPages` blocks | Already off. Dead code, still contains fake sites and "Offre 1" | `App.tsx:350`, `364-369` |
| Provider console | Route renders `ProviderUnavailable`, not the mock shell | `App.tsx:397` area; `ProviderUnavailable` at line 166. The mock `ProviderShell` function still exists in the file |
| eureka-server, config-service | Not in compose, k8s, or CI matrices. Unused. Deleting them is optional and out of scope unless asked | `docs/legacy-and-hygiene.md:9-21` matches a fresh grep. VERIFIED unused by compose/CI |

Do **not** delete weekly-hours (V2, entity, tests). It is real schema on this branch. Runtime behaviour was **not** executed. The commit message says UNVERIFIED (`2c16ea6`). Code presence is VERIFIED.

## 5. Component disposition

| Component | Action | Reason |
|---|---|---|
| api-gateway | modify | Keep JWT gate and header strip. Add routes `/api/v1/...`. Emit org id and site ids from membership, not from "org == site". |
| queue-service | modify | Split org vs site. Remove DemoData. Keep tickets, queues, hours, suspension of **new tickets**. Add `site_id`. Public ticket endpoint later. |
| appointment-service | modify | Remove allowlist and DemoData. Enforce org/site and suspension. Scope the unique index per organization. |
| profile-notification-service | modify | Scope preferences by organization. Email sender behind env SMTP. SMS stays a logging provider until configured. |
| staff-admin | modify | Create users **and** groups/claims from membership. Support manager + multi-site. Today invite forces role `agent` (`KeycloakAdminClient.java:232-241`). |
| eureka-server, config-service | keep (unused) | Out of scope. Do not wire them back in. |
| frontend | modify | One file `frontend/src/App.tsx` holds landing, client, tenant, and a disabled provider mock. React 19.1 (`frontend/package.json:16`). No unit-test script. |
| keycloak/bootstrap.sh | modify | Stop seeding clinic/agency as production data. Add realm role for provider admin by hand (D2), not a password in git. |
| Flyway migrations | modify | New versions only. Never edit V1/V2. |
| New platform service (tenant + billing + audit + reference data) | create | See section 10. Do not resurrect `origin/feat/tenant-service-branding` as-is. |
| docker-compose | modify | Project name is `tiko` (`docker-compose.yml:4`). Mission forbids touching Compose project `tiko`. See risk R-01. |
| k8s | modify later | Partial, no staff-admin workload in the smoke matrix note in git history; staff-admin is absent from `k8s/kustomization.yaml` check — NOT fully re-listed here. `k8s/secret.yaml` values are `REPLACE_WITH_*` placeholders. VERIFIED by read; values not repeated. |
| CI | modify | GitHub workflow **includes** an e2e job (`.github/workflows/ci.yml:55-139`) and ends with `docker compose down -v` on project `tiko-e2e` only. GitLab CI runs `mvn verify` and image jobs, **no Playwright** (`.gitlab-ci.yml` grep). Whether GitHub e2e has ever gone green: NOT VERIFIED (no `gh` run). |
| e2e | modify | 14 `test(` calls in `e2e/tests/*.spec.ts`. They assume seeded clinic/agency users. |

## 6. `origin/feat/tenant-service-branding`

VERIFIED `git log` / `git ls-tree` / `git diff`:

- **No merge base** with HEAD (`git diff HEAD...origin/feat/tenant-service-branding` -> fatal: no merge base). History is not an ancestor of this branch. Merging would be a graft, not a rebase.
- Tip `a6abd8e` message `my last commit`.
- Contents worth knowing: `backend/tenant-service` (Spring Boot 4.1.2, port **8084**, DB `tenants`), table `tenant(id, slug, name, plan, status, config_json)`, seed of Clinique Al Amal / Agence Guéliz as ACTIVE STARTER/PRO (`V2__seed_tenants.sql`), `k8s/tenant-service.yaml`.
- Port 8084 is **staff-admin's port** on this branch (`docker-compose.yml` `STAFF_ADMIN_URL` ...8084).
- No Stripe, no invoice, no offer table, no membership, no organization/site split. Branding is a JSON blob on one tenant row.
- Reuse: ideas only (dedicated service, Flyway, JSON branding). Do not copy the seed, the schema, or the port. Do not merge the branch.

`.env.phase2` is **tracked** on that branch (mode 100644, commit `a6abd8e`). Classification of `KEY=value` lines, values never printed:

| Class | Count |
|---|---|
| Keys total | 31 |
| Non-secret config (ports, names, usernames, urls) | 19 |
| Real-looking secret values (non-empty, not a replace/placeholder pattern) | 12 |
| Explicit placeholders | 0 |

Those 12 are password variables (Keycloak admin, Postgres, four DB passwords, five Tiko user passwords, provider admin). They live on the remote branch. Rotation is the owner's call. This Phase 0 does not print them and does not commit them. Current branch `.env` is gitignored (`.gitignore:1`). `.env.example` on HEAD uses `replace-with-...` placeholders. VERIFIED.

`docs/legacy-and-hygiene.md:59` says `.env` was never committed on any branch. That sentence is about the filename `.env`, not `.env.phase2`. `.env.phase2` **is** committed on `origin/feat/tenant-service-branding`. VERIFIED.

## 7. Flyway and empty start

VERIFIED in all three services' `application.properties`:

```
spring.flyway.baseline-on-migrate=true
spring.flyway.baseline-version=1
spring.jpa.hibernate.ddl-auto=validate
```

Flyway behaviour this config implies (documented in `docs/migrations.md:7-18`, consistent with Flyway's baseline-on-migrate rule):

- **Empty schema:** history table is absent and schema is empty, so V1 runs, then V2 (queue only). Baseline is not applied. Result: tables, **zero business rows from SQL**.
- **Then** `DemoData` `ApplicationRunner` inserts clinic/agency (queue) and three appointments if the table count is 0. A fresh database is therefore **not** empty after boot. VERIFIED in code; not booted.
- **Non-empty schema without `flyway_schema_history`** (old `ddl-auto=update` databases): Flyway baselines at version 1, **skips V1**, applies V2. It will not notice if the live tables drifted from V1. `ddl-auto=validate` may still fail startup if entities and tables disagree. It will not fail if the drift is "extra column" in some cases — NOT VERIFIED against a live DB.
- **Production note already in repo:** turn `baseline-on-migrate` off after one audited adoption (`docs/migrations.md:20-29`).

Empty-start target (R14/R15), not implemented:

1. New volume / new Compose project `tiko-local` only (see R-01).
2. V1+V2 stay. New `V3__...` scripts add columns and reference tables. Never edit V1/V2.
3. Delete `DemoData` runners.
4. Reference rows (types, offers with placeholder minor amounts, modules, roles, permissions) inserted by Flyway in the **platform** database, not by Java seeders, not by the UI.
5. Queue and appointment databases start with schema and **no** establishment row.
6. Keep `baseline-on-migrate=true` only so an old volume still boots. New project `tiko-local` has no old volume, so it takes the empty path. Do not point `tiko-local` at the `tiko` volume.

`db/init.sh` creates three databases (queue, appointments, profiles) and roles. No tenant database yet. VERIFIED.

## 8. Tests (counted, not executed)

`@Test` counts from source, 2026-11-19. None were run. "Green" is NOT VERIFIED.

| Module | @Test | Isolation-relevant |
|---|---|---|
| queue-service | 72 | `QueueTenantTest` 10, `QueueCrudTest` 27 (includes cross-site admin), `TenantBackfillTest` 3 |
| appointment-service | 26 | `AppointmentTenantTest` 13. One test `@Disabled`: suspended establishment (`AppointmentServiceTest.java:119`) |
| staff-admin | 18 | `StaffAuthorizationTest` 15 (forged headers, other tenant, audience, wrong key), `KeycloakAdminClientTest` 3 |
| api-gateway | 15 in `*Test.java` plus `ApiGatewayApplicationTests.contextLoads` (1) | `AuthenticatedRequestTest` 5 (forged headers stripped), `AuthenticatedUserTest` 4 (group parsing) |
| profile-notification-service | 7 | Subject isolation only (`listsNotificationsOnlyForCurrentSubject`, `cannotMarkAnotherUsersNotificationRead`). No org/site tests |
| frontend | 0 | `package.json` scripts: dev, build, preview, typecheck. No test runner |
| e2e Playwright | 14 `test(` | `isolation.spec.ts` 4, `crud.spec.ts` 4 (two are cross-site writes), `catalogue.spec.ts` 1 (suspension hides catalogue) |
| eureka / config-service | present, not in CI matrix | not part of the product |

CI: GitHub `backend` job runs `mvn verify` for the five active services. E2E job is in the same workflow and is not `if: false`. GitLab has no e2e job. Historical pass/fail: NOT VERIFIED.

## 9. Identity options (checkpoint)

### Option A — recommended default

One realm `tiko` for authentication. Business DB holds `membership(user_id, organization_id, role_code)` and `membership_site`. Token carries `organization_id` and authorized site ids. Services re-check membership for sensitive writes. Every query filtered by `organization_id` in **one** repository base, plus site filter for staff. End-client appointment accounts are membership rows, not a global Tiko customer. Public tickets do not create a user.

Code impact:

| Area | Change | Effort |
|---|---|---|
| `keycloak/bootstrap.sh` | Keep one realm. Stop treating `/tenants/clinic` as the product model. Add group or protocol-mapper shape the gateway already understands: `/tenants/{org}/sites/{site}` (`AuthenticatedUser.java:62-66`). Create those groups from the admin API at activation (D9). | M |
| `AuthenticatedUser` / `AuthenticatedRequest` | Already emit org and site headers for the nested shape. Flat `/tenants/{id}` must stop meaning both. | S |
| queue / appointment / profile `CurrentUserResolver` | Read org **and** site. Reject body org/site that is not in the token. | M |
| New platform DB | membership is source of truth. Token is a cache. Sensitive actions re-read membership. | M |
| `StaffController.sites()` | Today ignores nested groups (`StaffController.java:129`). Must learn the new path or it will 403 every new admin. | S |
| `KeycloakAdminClient.groupId` | Must create the child group, not only look up clinic/agency. Needs `manage-users` (already granted) plus the ability to create groups. **Creating groups needs `manage-users` is not enough** — Keycloak group create is `manage-users` for membership but group **creation** requires `manage-realm` or a fine-grained group permission. NOT VERIFIED against a live Keycloak 26.7. If creation is forbidden, activation cannot be fully automatic without widening the service account. This is the main security tradeoff of A. | M, possible B4 later |
| End clients | Same email can exist once in the realm. Two clinics => one Keycloak user, two membership rows. Queries **must** take organization from the public slug / selected membership, never "all rows for this subject". Appointment unique index must include `organization_id`. Profile PK must include `organization_id`. | M |
| Tests | Cross-org leak suite: tickets, appointments, staff, queues, billing, audit, public `/o/{slug}` | M |

Risks of A: email uniqueness couples identities; a missed `organization_id` predicate leaks; widening Keycloak group-create rights increases blast radius (`docs/staff-admin.md`). Mitigation: membership re-check, one repository filter, leak tests in CI.

### Option B — separate accounts per organization

Either `email` namespaced (`user` cannot reuse the same email; Keycloak email is unique per realm — VERIFIED as a product constraint stated in the brief, not re-checked in Keycloak docs this session) or **one realm per organization**.

| Variant | Code impact | Effort | Risk |
|---|---|---|---|
| B1 namespaced username, fake unique email | Breaks password reset (D6, native Keycloak email) and staff invites. Still one realm. | M | Users cannot use their real email twice. Easy to get wrong. Not recommended. |
| B2 one realm per organization | `frontend/src/keycloak.ts` is a single realm. Gateway `provider.jwt.realm` / issuer is one value (`application.properties:20`, compose `PROVIDER_JWT_ISSUER`). staff-admin admin URL is one realm. Bootstrap is one realm. Issuer becomes dynamic per request. JWKS cache per realm. k8s and compose grow with tenants or Keycloak Organizations feature (not used; NOT VERIFIED that 26.7 Organizations solves email uniqueness). | L | Operational load on a slow machine. Easy to mis-route tokens. Stronger isolation. |

Recommendation remains **A**, because the gateway already has the nested group parser, the machine cannot host a realm per tenant, and R10 is enforceable with a mandatory `organization_id` predicate plus leak tests. B2 is the alternative if the owner rejects shared Keycloak users.

## 10. Where the new domains live

Do **not** add two new Spring Boot processes. Compose already runs Keycloak, Postgres, four services, gateway, frontend. queue-service Dockerfile health `start-period` is **40s** (`backend/queue-service/Dockerfile:17`). The brief says boot can take ~2 minutes. That mismatch is a likely false-unhealthy. NOT VERIFIED at runtime. Adding more JVMs makes it worse (each service `mem_limit: 512m`, gateway 768m, Keycloak 1g, Postgres 1g).

Decision to apply in Phase 1 unless the checkpoint rejects it:

- **One new service** `backend/platform-service` on port **8085** (8084 is staff-admin).
- **One new database** `platform` created from `db/init.sh` (same pattern as the other three).
- It owns: establishment types, offers, modules, roles, permissions, organization, site, membership, branding, subscription, invoice, payment, webhook_event, audit_log, the daily billing job.
- queue-service keeps queues, tickets, weekly hours.
- appointment-service keeps appointments.
- staff-admin keeps Keycloak user admin calls (platform-service calls it or shares the admin client — prefer **one** admin client, the existing `tiko-staff-admin`, called by platform-service **or** staff-admin, not a second secret). Exact split logged as an assumption at implementation time.
- No Eureka. Gateway gets explicit routes only (existing style, `application.properties:37-62`).

Cross-service suspension: platform is the source of `organization.status`. queue and appointment must not trust a client flag. Practical mechanism on this stack: the access token is minted only for ACTIVE orgs **or** each service calls platform with the gateway's service account. Token-only is not enough for "suspend takes effect before token expiry" (access token lifespan is 300s, `bootstrap.sh:214`, so up to 5 minutes of lag). A server-side status read is required for ticket/appointment creation. That is the Slice 3 gap, now in scope of Step 4.

## 11. Top 10 migration risks

| # | Severity | Risk |
|---|---|---|
| R-01 | Critical | `docker-compose.yml:4` sets `name: tiko`. The mission forbids starting projects `tiko`, `tiko-phase2`, `tiko-audit`. Phase 1 must change the compose project name to `tiko-local` **before** any `docker compose up`, and must not run `down -v`. Which of `name:` vs `COMPOSE_PROJECT_NAME` wins was **not** executed. |
| R-02 | Critical | `organization_id` means "site id" in queue and appointment (`Appointment.java:58`, `Establishment.java:52`). A naive new column with the same name will authorize the wrong tenant. |
| R-03 | Critical | No central org filter. Ad-hoc `requireSite`. Profile data is global per subject. Appointment unique index is global per subject+time. |
| R-04 | High | Keycloak email unique in one realm vs R10. Option A is safe only with membership filters and leak tests. |
| R-05 | High | staff-admin cannot create tenant groups today, and its service account may lack group-create permission (NOT VERIFIED live). Activation (D9) can block here. |
| R-06 | High | `baseline-on-migrate=true` will adopt a drifted database. DemoData repopulates clinic/agency whenever the establishment table is empty. |
| R-07 | High | appointment-service ignores `active`. Suspension will not block bookings until Step 4. |
| R-08 | High | Removing seeds breaks 14 Playwright tests and any manual login that uses `client` / `agent` / `admin`. Unit tests that embed `clinic`/`agency` must create rows themselves. |
| R-09 | Medium | `origin/feat/tenant-service-branding` has no merge base and a committed `.env.phase2` with 12 real-looking secrets. Merging it imports both. |
| R-10 | Medium | Gateway pins `spring-web` `7.1.0-RC2` (`backend/api-gateway/pom.xml:36-38`). Keycloak runs `start-dev`. Custom JWT verifier (`JwtUtil`) is not Spring Security, while staff-admin is. Two different JWT stacks must stay equivalent. Public ticket endpoints (no token) must be allow-listed explicitly or the filter returns 401 (`JwtAuthenticationFilter.java:59-74`; public paths are only `/actuator/**` and `/auth/keys`). |

Also noted, not in the top 10: landing claims ("2 340 tickets", avatar stack) are false; `App.tsx` is a single large module; queue healthcheck start-period 40s vs slow boot; GitHub e2e job runs `down -v` on `tiko-e2e` only (acceptable, not on `tiko`).

## 12. Phase 1 build plan

Branch to create after checkpoint: `feature/saas-multitenant` from current HEAD. No push. No merge of `feat/tenant-service-branding`.

Compose rule for every step that needs Docker: edit `name:` to `tiko-local` first; never `down -v`; never start `tiko`.

Estimates are engineering time, not calendar promises. Tests are written first. "Green" is claimed only with command output.

### Step 1 — Data model, reference data, empty start

Touch: `db/init.sh` (database `platform`); new `backend/platform-service` (port 8085) with Flyway V1 reference tables from section 7 of the brief; queue V3 adding `site_id` and **redefining** org vs site without editing V1/V2; appointment V2 same; delete both `DemoData` classes; gateway route for `/api/v1/reference/**` read-only; frontend landing/search empty states when the establishment list is empty (no new offers UI yet).

Tests: platform Flyway on empty Postgres (Testcontainers, already a dependency on the branding branch's pom — add it here fresh) asserts reference rows exist and organization count is 0; queue/appointment tests no longer need DemoData; a test that boots queue context asserts establishment count 0.

Acceptance: fresh schema has reference data only; no clinic/agency insert in `src/main`; `show` of UI strings "2 340", "Offre 1", "File active" removed or behind nothing (deleted).

Effort: 2–3 days. Blocker: R-01 if Docker is used. Testcontainers does not need the `tiko` project.

### Step 2 — Two-level isolation

Touch: gateway group mapping; three `CurrentUser` types; repository filter helper in queue, appointment, profile, platform; staff-admin group parser; Keycloak group path helper.

Tests (must stay in the step report): org X cannot read org Y tickets, appointments, queues, staff, billing, audit; agent of site A cannot read site B; forged `X-Auth-*` stripped (existing gateway tests extended); public `/o/{slug}` cannot pass another slug's id in the body.

Acceptance: those tests pass. If they cannot be fixed inside the step, stop (B5).

Effort: 3–4 days. Depends on identity choice.

### Step 3 — Registration, payment, activation

Touch: platform registration API; Stripe `PaymentProvider` interface; webhook controller; audit writes; Keycloak admin call to create the admin user + membership groups; email verification gate before checkout (D6).

Env: `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`. If absent (B2), still test signature verification with locally generated signed payloads. No card fields in entities.

Tests: unsigned webhook 400 and no status change; bad signature 400; duplicate `event_id` no second effect; redirect URL does not activate; status stays `PENDING_PAYMENT` until PAID; audit row written.

Effort: 3–4 days.

### Step 4 — Billing job and suspension

Touch: daily job, `Clock` injectable, invoice states, suspension flag published so **appointment-service** refuses creates (fix `known-gaps.md`). Admin UI "payment required" can be a minimal page; full UI is Step 6.

Tests: signup on day 18 of a 30-day month => 13/30; D-2 warning; due; D+1; D+2; D+3 suspend; PAID webhook reactivates; second job run is a no-op. Timezone `Africa/Casablanca`.

Effort: 2 days.

### Step 5 — Modules, quotas, permissions

Touch: `role_permission` reads; module gate returning 403; `max_sites` / `max_agents` at create; upgrade/downgrade rules (D5) as data-driven checks.

Tests: one 403 per gated module and per forbidden role action, called without the UI.

Effort: 2 days.

### Step 6 — UI, branding, public page, landing

Touch: split `App.tsx` only as far as needed to attach real data (no drive-by rewrite); menus from permissions + modules; site switch only if >1 site; wizard after payment; `/o/{slug}` + QR; landing sections from DB offers; mobile menu `onClick`; remove dead demo buttons.

Tests: Playwright journey with a signed test webhook (not a live Stripe card unless keys exist). Grep gate: no `Offre 1`, no `2 340`, no `File active`.

Effort: 3–4 days. This is the largest UI risk because the current UI is one file.

### Step 7 — Provider console, audit, notifications

Touch: `SUPER_ADMIN` hand-created in Keycloak (no password in git); provider endpoints 403 for org admins; audit viewer; SMTP via env to a Mailhog/Mailpit service on `tiko-local` only; SMS logging provider, UI label "non actif" unless configured.

Tests: provider suspend writes audit; org admin 403; mail catcher receives the warning message (if Docker is allowed). Otherwise the mail test is NOT PROVEN and must be labeled as such.

Effort: 2–3 days.

### Final docs

Update README run instructions (`COMPOSE` project `tiko-local`), `docs/DECISIONS.md` (assumptions + legal placeholders), `docs/known-gaps.md`. List PROVEN vs CLAIMED.

## Corrections to the brief's "known state"

| Claim in the brief | Result |
|---|---|
| React 18 vs 19 unknown | **19.1.0** VERIFIED `frontend/package.json:16` |
| Prototype button removal may be uncommitted | **Committed** locally as `84b390b`, not pushed. VERIFIED |
| `tiko.organizations=clinic,agency` | VERIFIED, appointment-service only |
| Appointments bookable when suspended | VERIFIED in code + disabled test. Runtime NOT VERIFIED |
| Services trust `X-Auth-*` | VERIFIED for queue, appointment, profile. **False for staff-admin**, which validates JWT |
| Gateway RS256, audience `tiko-api`, strips forged headers | VERIFIED |
| RC dependency in the gateway | VERIFIED `spring-web` `7.1.0-RC2` |
| `baseline-on-migrate=true` | VERIFIED, three services |
| No frontend unit tests | VERIFIED |
| CI e2e never run on GitHub | Job **exists** and is not disabled. Whether a run succeeded: NOT VERIFIED |
| Compose project `tiko-local` | **False for this file.** `name: tiko` VERIFIED. CI e2e uses `COMPOSE_PROJECT_NAME=tiko-e2e` |
| Keycloak 26 dev mode | Image **26.7.5**, `start-dev`. VERIFIED |
| Postgres 17, DBs tiko / appointments / profiles | VERIFIED compose + `db/init.sh`. Database name comes from `QUEUE_DB_NAME` (example: `tiko`) |
| Weekly hours branch unverified | Code and V2 and unit tests exist. Not executed this session |
