# Tiko — Gap report (Phase 1, read-only)

Date: 2026-11-21. Branch `feature/saas-multitenant`, commit `84b390b`.
Nothing was built, run or tested. I only read files.

**How to read this report**

- **VERIFIED** = I opened the file and saw it. A file path is given.
- **ASSUMED** = my guess, or something I could not check without running the app.
- Gap size: **none** (already done), **small** (a few files), **big** (new tables, new service, or a redesign).

**About the existing `docs/gap-analysis.md`:** I checked its main claims against the code. They are still true.
One update: it describes branch `wip/step19-weekly-hours-unverified`. You are now on `feature/saas-multitenant`, but the commit is the same (`84b390b`).
So **none of its "Phase 1 build plan" has been started**. There is no platform service, no `organization` table, and no Stripe code yet. VERIFIED (`git log`, file list).

---

## 0. The system today, in one picture

```
 Browser (React, one big file App.tsx)
    |  logs in with Keycloak (everyone has an account, even customers)
    v
 api-gateway  -- checks the JWT, removes fake X-Auth-* headers,
    |            adds X-Auth-Subject / Roles / Site-Ids from the token
    +--> queue-service        (establishments, queues, tickets, opening hours)   DB "tiko"
    +--> appointment-service  (appointments)                                     DB "appointments"
    +--> profile-service      (customer preferences, notifications)              DB "profiles"
    +--> staff-admin          (invite agents in Keycloak; checks the JWT itself)
```

The most important fact: **today, "organization" and "site" are the same thing.**
An establishment called `clinic` has `organization_id = "clinic"`. There is no real organization above the sites.
VERIFIED: `Establishment.java` (organization id defaults to the id), `Appointment.java:58`, `AuthenticatedUser.java` (comment "organisation and site are the same id").

The target wants this instead:

```
 Organization (pays Tiko, has ONE status, ONE plan)
   ├── Site A ──> queues ──> tickets / appointments
   ├── Site B ──> queues ──> ...
   └── Staff (each staff member is linked to one or more sites)
```

---

## 1. Tenant model and isolation

| Target requires | What exists (VERIFIED unless marked) | Gap | Risk |
|---|---|---|---|
| A real `organization` record (the paying client) | None. No `organization` table in any migration (`backend/*/src/main/resources/db/migration/`). Only a text column `organization_id` that holds the **site id** | **big** | High: a new column with the same name could silently mean "site" in old code |
| Several sites per organization | `establishment` table = a site. But each establishment is its own "organization" | **big** | High |
| Staff assigned to one or more sites | Keycloak groups `/tenants/{site}` (`keycloak/bootstrap.sh`). A user can be in several groups, so multi-site works **technically** | small | Medium: only 2 groups exist (`clinic`, `agency`), created by a script, not at signup |
| Isolation by `organization_id` **and** `site_id` | Only the site is checked: `user.requireSite(...)` in `QueueService.java`, `AppointmentService.java`. The org header `X-Auth-Org-Ids` is sent by the gateway but **no service reads it** (`CurrentUserResolver.java` in queue reads only `X-Auth-Site-Ids`) | **big** | Critical |
| Checked **centrally** on the server | Not central. Each method calls `requireSite` by hand (about 15 calls in `QueueService.java`). If one call is forgotten, data leaks | **big** | Critical |
| Gateway understands org + site | Partly ready: `AuthenticatedUser.java` already parses `/tenants/{org}/sites/{site}`. But staff-admin only reads the flat shape `/tenants/{site}` (`StaffController.java`, `sites()` method) | small | Medium |
| Services cannot be reached without the gateway | Yes in Docker: queue/appointment/profile have no `ports:` and the network is internal (`docker-compose.yml`). staff-admin checks the JWT itself | none | Low (but if a port is ever opened, queue/appointment trust any header) |
| Customer data scoped per organization | No. "My tickets" / "my appointments" search by user id only, across all establishments (`QueueService.myActiveTickets`, `AppointmentService.myAppointments`) | big (but disappears if customers have no account, see area 5) | Medium |

---

## 2. Statuses, billing, Stripe, daily job

| Target requires | What exists | Gap | Risk |
|---|---|---|---|
| One status field: `PENDING_PAYMENT, ACTIVE, PAST_DUE, SUSPENDED, CANCELLED` | Only a boolean `active` on each **establishment** (`V2__establishment_weekly_hours.sql`, `Establishment.java`). No enum, no organization-level status | **big** | High |
| Only the platform changes status, never a screen | **Opposite today.** A site admin can suspend/reactivate their own establishment: `PUT /api/establishments/{id}/status` (`QueueController.java`, `QueueService.setEstablishmentActive`), and the front-end calls it (`api.ts` `setEstablishmentActive`) | **big** | High (conflict, see section "Conflicts") |
| Forbidden transitions refused + audit log | No status machine, no audit table. VERIFIED by search: no `audit` in any Java/SQL file | **big** | Medium |
| Stripe test mode behind a `PaymentProvider` interface | Nothing. Search for `stripe`, `webhook`, `invoice`, `subscription` finds **zero** hits in code | **big** | High (money + security) |
| Signed webhook sets `ACTIVE`; duplicate/old events ignored | Nothing. Also, the gateway has no public route for a webhook: only `/actuator/**` and `/auth/keys` are public (`api-gateway/.../application.properties`) | **big** | High: an unsigned webhook would be a way to activate accounts for free |
| Daily job (Africa/Casablanca): `PAST_DUE` at day D, `SUSPENDED` at D+3 | Nothing. No `@Scheduled` anywhere | **big** | Medium (timezone and date bugs are easy) |
| `PAST_DUE` = full access + banner | No banner component, no status shown in the UI | small (UI) | Low |
| Suspension reason `UNPAID` / `MANUAL` | Nothing | **big** (part of status work) | Medium: `MANUAL` must win over a payment |
| While suspended: no new tickets/appointments, staff blocked, old tickets read-only | Partly: `takeTicket` refuses when establishment is not active (`QueueService.java`, "this establishment is suspended"). **Appointments are NOT blocked** (`docs/known-gaps.md`, disabled test `AppointmentServiceTest.rejectsAppointmentOnASuspendedEstablishmentUntilSlice3`). Staff is not blocked | **big** | High |
| Server reads the **real** status on each creation (not the JWT) | queue-service reads its own `active` column, so yes for tickets. appointment-service reads nothing | small for tickets, **big** for appointments | High: the token lives 300 s (`bootstrap.sh`), so a token alone would give up to 5 min of free access |
| First month prorated, then full month every 1st | Nothing | **big** | Medium |

---

## 3. Plans and modules

| Target requires | What exists | Gap | Risk |
|---|---|---|---|
| Plans Essentiel / Pro / Multi-sites, limits **in a table** | No plan anywhere in the backend. The landing page shows fake "Offre 1 / 2 / 3" (`App.tsx`, `Landing`, pricing section) | **big** | Medium |
| Limits: sites (1 / 3 / unlimited), staff (3 / 10 / unlimited) | No limit checked on `createEstablishment` or on staff invite | **big** | Medium |
| Modules locked in Essentiel: MANAGER, transfer, branding, export, reminders | None of these modules is gated. Ticket **transfer** and **export** do not exist at all. **Branding** exists a little (`color`, `tint` columns on establishment). **Reminders**: only a notification type `APPOINTMENT_REMINDER` and a preference flag (profile-service), no sender job | **big** | Medium |
| Audit visible to ORG_ADMIN only in Multi-sites | No audit at all | **big** | Low |
| SMS shown as "not active" | Profile page has an "SMS" toggle (`App.tsx`, label `'SMS'`). It looks active. No SMS is sent anywhere (ASSUMED from search: no SMS provider class) | small | Low (but misleading to the user) |
| Locked module visible with "included in Pro", and **403 from the server**, each service checks itself | No module check in any service | **big** | High: a hidden button is not security |
| Upgrade now with prorata; downgrade at next due date; no change while PAST_DUE/SUSPENDED | Nothing | **big** | Medium |

---

## 4. Roles and permissions

```
 Target:      AGENT  <  MANAGER  <  ORG_ADMIN      +   SUPER_ADMIN, SUPPORT (platform)
 Today:       agent      (none)     admin (per site)   client (customer)
```

| Target requires | What exists | Gap | Risk |
|---|---|---|---|
| `AGENT` | Realm role `agent` (`bootstrap.sh`). Can use counter and appointments of its sites | small (rename) | Low |
| `MANAGER` (their sites) | Does not exist | **big** | Medium |
| `ORG_ADMIN` (whole org, **explicitly** on all sites) | Role `admin`, but it is limited to the sites in its groups. Good point: admin is **not** a bypass (`CurrentUser.requireSite` checks the site even for admin) | small→big | Medium: "whole org" must stay an explicit list of sites, not "skip the check" |
| `SUPER_ADMIN` (all tenants) | Does not exist. The provider console route shows "unavailable" (`App.tsx`, `ProviderUnavailable`). A mock `ProviderShell` exists but is not used | **big** | High (most powerful role) |
| `SUPPORT` (read-only, all tenants) | Does not exist | **big** | Medium |
| Plan and status only **reduce** rights | No plan/status checks, so nothing to combine yet | big | Medium |
| Always at least one active ORG_ADMIN | No check. staff-admin can disable/remove members (`StaffController.java`: `setEnabled`, `remove`) without counting admins. Also: invite **always** gives role `agent` (`KeycloakAdminClient.assignAgentRole`) | **big** | Medium: an org could lock itself out |
| Role `client` for customers | Exists and is given to every self-registered user (`bootstrap.sh`, `default-roles-tiko`). Target has **no customer accounts** | remove | see conflicts |

---

## 5. Public customer flow and QR

| Target requires | What exists | Gap | Risk |
|---|---|---|---|
| Customers have **no account** | Every client screen needs login: `protect(...)` on `/home`, `/search`, `/tickets`, `/appointments` (`App.tsx` routes). Every API needs a token (gateway). Landing button "Créer un compte" opens Keycloak | **big** | High (conflict) |
| Public ticket via QR / link | No public endpoint. `takeTicket` needs a `CurrentUser` (`QueueController.java`) | **big** | High: a public endpoint is open to spam; needs a rate limit (ASSUMED need) |
| QR identifies a queue in a site; org and site derived from it | Half done: `POST /api/tickets` takes only `queueId`, and the establishment comes from the queue (`QueueService.takeTicket`). No QR, no public token in the URL (today queue ids are small numbers 1, 2, 3 that are easy to guess) | small→big | Medium: a QR should carry a random code, not a counter |
| Appointment by email + management link | Appointments are tied to `owner_subject` (Keycloak user id), with a unique index on `(owner_subject, starts_at)` (`appointment V1__baseline.sql`). No email, no link token | **big** | Medium |
| Limit of active appointments per email | Only "one appointment at the same time per user" | small | Low |
| Neutral "service unavailable" message when suspended | Today the error text is "this establishment is suspended" (`QueueService.java`), shown to customers. The catalogue hides suspended establishments (ASSUMED from e2e test `catalogue.spec.ts`) | small | Low (it reveals the billing problem of the client) |
| (not in target) public catalogue of all establishments | Exists: `/search` lists every establishment of every tenant (`QueueService.establishments`) | remove or keep? | see conflicts |

---

## 6. Front-end: screens, theme, reuse

**Stack (VERIFIED `frontend/package.json`):** React 19.1, Vite 8, TypeScript, Tailwind 4, `wouter` (router), `lucide-react` (icons), `keycloak-js`. No test runner.

**Shape:** almost everything is in **one file**, `frontend/src/App.tsx` (400 lines but ~100 KB: very long lines). Styles in `index.css`, `tiko.css`, `workspace.css`.

| Screen (route) | State today | Reusable for the prototype? |
|---|---|---|
| Landing `/` | Polished. Customer-oriented ("Fini la file"), fake numbers, "Offre 1/2/3", dead links, mobile menu does nothing | **Yes, the look.** Rewrite text for B2B and real plan names |
| Login / register `/login` `/register` | Sends to Keycloak | Partly (staff login only) |
| Client home, search, establishment, success, tickets, appointments, profile | Real API calls, need login | **Yes, the visuals** (ticket card, phone frame, establishment card). Must become public pages |
| Tenant space `/tenant/:page` with sidebar: Tableau de bord, Guichet, Rendez-vous, Sites, Files, Agents, Statistiques, Offre | Guichet, Rendez-vous, Sites/Files (via schedule editor), Agents are real. Statistiques and Offre show "Non disponible". Mock blocks hidden by `showMockAdminPages=false` | **Yes, the best base.** Sidebar, top bar, site switcher, tables, stat tiles |
| Provider console `/provider` | Shows "unavailable". A mock `ProviderShell` ("CONSOLE FOURNISSEUR") still exists in the file | **Yes** for SUPER_ADMIN / SUPPORT screens |
| `/decisions` | Prototype page "Décisions ouvertes" | Not needed |

**Reusable components (VERIFIED names in `App.tsx`):** `Brand`, `Button` (kinds teal / dark / light), `Pill`, `StatTile`, `SmoothChart`, `ConfirmDialog`, `EstablishmentCard`, `SectionTitle`, `AvatarStack`, `ScheduleEditor`, `TenantShell`, `ClientShell`, `ProviderShell`, `NonDisponible`. CSS classes like `soft-card`, `table-card`, `plan-card`, `phone-shell`.

**Vocabulary / dictionary:** no i18n. All texts are French strings written directly in the code. No RTL. Organization type only exists as a free `category` text ("Clinique"). VERIFIED by search (no `i18n`, `dictionary`, `t(` helper).

---

## The 5 biggest gaps, ranked

1. **No organization above sites, no central isolation.** `organization_id` really means "site id", and each service checks the site by hand. Everything else (plans, status, roles) needs a real organization first.
2. **No billing at all**: no status enum, no Stripe, no webhook, no daily job, no audit log. And today a site admin can switch "suspended" on and off from a screen.
3. **Customers must log in**, but the target says they have no account. The public QR ticket and the email appointment with a link need new public endpoints and a gateway change.
4. **Roles are too simple**: no MANAGER, SUPER_ADMIN, SUPPORT; invite always makes an agent; no "last admin" protection.
5. **No plans and no module gates** on the server (no 403 anywhere for a locked module), and appointments ignore suspension.

---

## Things in the target that conflict with the real code

| # | Target says | Code does | Where |
|---|---|---|---|
| C1 | Only the platform changes status | A site admin suspends/reactivates via `PUT /api/establishments/{id}/status`, and the UI calls it | `QueueController.java`, `QueueService.setEstablishmentActive`, `api.ts` |
| C2 | Status is on the **organization** | Suspension is a boolean on each **establishment** (site) | `V2__establishment_weekly_hours.sql` |
| C3 | Customers have no account | Customers are Keycloak users with role `client`; all client pages and APIs need a token | `bootstrap.sh`, `App.tsx` `protect(...)`, gateway public paths |
| C4 | Org and site are separate | `organization_id == establishment id` everywhere | `Establishment.java`, `Appointment.java:58`, `AuthenticatedUser.java` |
| C5 | System starts empty | `DemoData` inserts Clinique Al Amal / Agence Guéliz and 3 appointments at boot; Keycloak script creates test users and groups; appointment-service has a hard-coded list `tiko.organizations=clinic,agency` | `queue-service/.../DemoData.java`, `appointment-service/.../DemoData.java`, `bootstrap.sh`, `appointment-service/.../application.properties` |
| C6 | QR identifies one queue in one site | A public `/search` lists **all** establishments of **all** clients (a marketplace) | `QueueService.establishments`, `App.tsx` `SearchPage` |
| C7 | Appointment linked to an email | Appointment linked to a Keycloak user id, unique per user + time | appointment `V1__baseline.sql` |
| C8 | Landing is a B2B showcase with real plans | Landing talks to end customers and shows fake plans and numbers | `App.tsx` `Landing` |
| C9 | Profile/notifications per customer account | A whole service (profile-notification) stores preferences per customer account; with no accounts it loses its purpose (ASSUMED: it could be reused for staff preferences or removed) | `profile-notification-service` |
| C10 | e2e and tests | 14 Playwright tests and many unit tests assume clinic/agency data and logged-in customers. They will break | `e2e/tests/*.spec.ts`, `*TenantTest.java` |

---

## Front-end theme found

VERIFIED in `frontend/src/index.css` (values are HSL; hex values are my **approximate** conversion).

| Token | Light | Dark | Approx. hex (light) | Use |
|---|---|---|---|---|
| `--primary` / accent teal | `164 67% 38%` (sidebar/accent) | `164 67% 48%` | ≈ `#1fa38a` (the most used hex in the CSS, 58 times) | buttons, active nav, charts |
| `--foreground` (deep navy) | `216 34% 15%` | `155 30% 94%` | ≈ `#192433` | text, dark buttons |
| `--background` (mint white) | `155 45% 97%` | `220 38% 10%` | ≈ `#f4fbf8` | page |
| `--muted` | `155 24% 93%` | `215 25% 19%` | — | soft surfaces |
| `--border` | `158 22% 86%` | `215 25% 26%` | — | lines |
| `--destructive` (coral) | `5 72% 55%` | `5 72% 58%` | ≈ `#df473a` | errors |
| `--chart-2` (warm orange) | `28 88% 62%` | — | ≈ `#f39849` | charts, highlights |
| `--radius` | `1.15rem` | | | very rounded cards |

- **Fonts:** `Plus Jakarta Sans` (text, weights 400–800) and `DM Mono` (numbers, labels), loaded from Google Fonts. Serif fallback Georgia.
- **Dark mode:** defined (class `.dark`), ASSUMED not switchable in the UI (no toggle found).
- **Style:** soft rounded cards (`soft-card`), pill navigation, gradient "mesh" hero, glass floating cards, small uppercase labels ("ESPACE ÉTABLISSEMENT").
- **Icons:** lucide-react.

---

## Proposed plan for the clickable prototype (not started)

**Goal:** a front-end-only prototype that lets you click through every target screen, with fake data in memory. No backend change, no Stripe, no Keycloak.

```
 frontend/src/prototype/
   store.ts        fake data in memory (one org, its sites, staff, queues)
   switcher.tsx    small panel: change plan / status / role / org type
   screens/*.tsx   the screens below
 route: /proto/*   (separate from the real app, so nothing breaks)
```

1. **Base** – reuse `index.css`, `tiko.css`, `workspace.css`, `Button`, `Pill`, `StatTile`, `TenantShell` look. Add a tiny dictionary file (`fr.ts` with keys) and 3 vocabulary sets (clinic / agency / counter).
2. **Signup flow** – showcase (B2B landing, real plan names) → choose type + plan → admin account → "check your email" → fake Stripe page (test mode look) → "activating…" → onboarding wizard (first site, first queue, invite staff).
3. **Org space** – dashboard, counter (Guichet), appointments, sites, queues, staff, plan page. Locked modules shown with an "Inclus dans Pro" badge. Banner for `PAST_DUE`, blocked screen for `SUSPENDED`.
4. **Public customer pages** – QR landing for a queue → take ticket → live ticket page; book appointment by email → "manage my appointment" link page; neutral "service indisponible" page.
5. **Platform console** – SUPER_ADMIN list of organizations with status, manual suspend (reason MANUAL), audit list; SUPPORT same but read-only.
6. **Scenario switcher** – one click to see the same screen as Essentiel vs Pro, ACTIVE vs PAST_DUE vs SUSPENDED, AGENT vs ORG_ADMIN.

Order: 1 → 3 → 4 → 2 → 5 → 6. Each step is reviewed by you before the next.

---

**STOP.** I wrote only this file. Waiting for your "ok" before doing anything else.
