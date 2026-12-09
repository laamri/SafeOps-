# SafeOps- (Tiko) Manual Test Checklist

> **Target Environment**: Local Docker Compose Stack (`tiko-local`)  
> - **Frontend URL**: `http://localhost:13001`  
> - **Keycloak Auth**: `http://localhost:19080` (Realm: `tiko`)  
> - **API Gateway**: `http://localhost:19888` (proxied via Frontend `/api/`)  
> - **Branch Context**: `wip/step19-weekly-hours-unverified`  
> - **Credentials**: All test passwords are located in your local `.env` (`TIKO_*_PASSWORD`).

---

## Seeded Test Accounts & Baseline Data

| Account | Realm Roles | Groups / Tenant Scope | Full Name | Primary Purpose |
|---|---|---|---|---|
| `client` | `client` | *(none)* | Sara Benali | End-user taking tickets, booking appointments |
| `agent` | `agent` | `/tenants/clinic` | Mehdi Karim | Counter agent at **Clinique Al Amal** (Casablanca) |
| `admin` | `admin`, `agent` | `/tenants/clinic` | Lina Berrada | Administrator at **Clinique Al Amal** |
| `agent-agency` | `agent` | `/tenants/agency` | Yasmine ElAmrani | Counter agent at **Agence Guéliz** (Marrakech) |
| `agent-nosite` | `agent` | *(none)* | No Site | Fixture account with no assigned site (fail-closed check) |

**Seeded Establishments & Queues**:
- **Clinique Al Amal** (`clinic`, Casablanca): Queue 1 ("Consultation générale", prefix `A`), Queue 2 ("Urgences", prefix `U`).
- **Agence Guéliz** (`agency`, Marrakech): Queue 3 ("Dépôt de dossier", prefix `D`), Queue 4 ("Retrait de documents", prefix `R`).

---

## A. Smoke Tests (Page Loading & Basic Routing)

| ID | Priority | Account | URL / Page | Steps (Click by Click) | Expected Result | Status | Notes |
|---|---|---|---|---|---|---|---|
| SM-01 | **P1** | Anonymous | `http://localhost:13001/` | 1. Navigate to `/`. | Landing page loads with navigation bar, hero section, statistics, and footer ([App.tsx:64-76](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L64-L76)). Zero console errors. | | Smoke |
| SM-02 | **P1** | Anonymous | `/login` | 1. From landing, click "Connexion" or navigate to `/login`. | Split auth page renders with artwork on left and "Se connecter" button on right ([App.tsx:75-80](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L75-L80)). | | Smoke |
| SM-03 | **P1** | `client` | `/home` | 1. Sign in as `client`.<br>2. Navigate to `/home`. | Client portal loads; header displays "Bonjour Sara" and proximity list shows open establishments ([App.tsx:89-95](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L89-L95)). | | Smoke |
| SM-04 | **P2** | `client` | `/search` | 1. Click "Rechercher" in top client navigation. | Search view displays filter tabs ("Tous", "Cliniques", "Administrations") and search input ([App.tsx:96-105](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L96-L105)). | | Smoke |
| SM-05 | **P2** | `client` | `/tickets` | 1. Click "Mes tickets" in top client navigation. | Ticket view loads; shows active ticket or "Aucun ticket actif" placeholder ([App.tsx:120-135](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L120-L135)). | | Smoke |
| SM-06 | **P2** | `client` | `/appointments` | 1. Navigate to `/appointments`. | Appointments view loads with tab filters ("Tous", "À venir", "Passés") ([App.tsx:136-149](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L136-L149)). | | Smoke |
| SM-07 | **P2** | `client` | `/profile` | 1. Click "Profil" in top client navigation. | Profile view renders notification preferences and notification history ([App.tsx:110-119](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L110-L119)). | | Smoke |
| SM-08 | **P1** | `agent` | `/tenant` | 1. Sign in as `agent`.<br>2. Navigate to `/tenant`. | Staff back-office loads; sidebar shows "Clinique Al Amal", tabs: Tableau de bord, Guichet, Rendez-vous ([App.tsx:173-179](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L173-L179)). | | Smoke |
| SM-09 | **P3** | Any | `/provider` | 1. Navigate directly to `/provider`. | Displays "Console fournisseur non disponible" access screen ([App.tsx:166-168](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L166-L168)). | | Deliberately disabled |
| SM-10 | **P3** | Anonymous | `/decisions` | 1. Navigate to `/decisions`. | Displays "TIKO · PROTOTYPE: Décisions ouvertes" roadmap page ([App.tsx:393](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L393)). | | Informational |

---

## B. Authentication & Session Management

| ID | Priority | Account | URL / Page | Steps (Click by Click) | Expected Result | Status | Notes |
|---|---|---|---|---|---|---|---|
| AU-01 | **P1** | `client` | `/login` | 1. Click "Se connecter" on `/login`.<br>2. Enter username `client` and password from local `.env`.<br>3. Click Sign In. | Redirects back to `/home`. User name "Sara Benali" and initials "SB" visible in top right ([auth.tsx:62-68](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/auth.tsx#L62-L68)). | | Core Login |
| AU-02 | **P1** | `client` | `/profile` | 1. Navigate to `/profile`.<br>2. Click "Se déconnecter". | Keycloak session is terminated; redirects back to public `/` landing page ([auth.tsx:99](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/auth.tsx#L99)). | | Logout |
| AU-03 | **P2** | Anonymous | `/login` | 1. Click "Créer un compte" on `/login`. | Redirects to Keycloak user registration form (`registrationAllowed=true` in [bootstrap.sh:212](file:///c:/Users/Destock-afric/final-version/SafeOps-/keycloak/bootstrap.sh#L212)). | | Self-registration |
| AU-04 | **P2** | Any | Keycloak | 1. Enter invalid credentials on Keycloak login page. | Keycloak displays error: "Invalid username or password". User remains unauthenticated. | | Auth error |
| AU-05 | **P1** | `client` | `/home` | 1. Sign in as `client`.<br>2. Press F5 (hard refresh). | Page reloads without prompting for login; session persists via Keycloak silent SSO check ([auth.tsx:38-42](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/auth.tsx#L38-L42)). | | Session persistence |
| AU-06 | **P2** | Anonymous | `/tenant` | 1. In a private/incognito window, navigate directly to `http://localhost:13001/tenant`. | `RequireAuth` interceptor catches unauthenticated state and redirects to Keycloak login with redirect URI ([auth.tsx:120-123](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/auth.tsx#L120-L123)). | | Guard redirect |

---

## C. Client Journey (Account: `client`)

| ID | Priority | Account | URL / Page | Steps (Click by Click) | Expected Result | Status | Notes |
|---|---|---|---|---|---|---|---|
| CJ-01 | **P1** | `client` | `/home` | 1. On `/home`, click on "Clinique Al Amal". | Navigates to `/establishment/clinic`. Displays address, open hours, and available queues ([App.tsx:88](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L88)). | | Navigation |
| CJ-02 | **P1** | `client` | `/establishment/clinic` | 1. Under "Consultation générale", click "Prendre un ticket". | Redirects to `/tickets`. Displays live ticket with code (e.g. `A-001`), position (`1er` or `2e`), and estimated wait ([App.tsx:120-135](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L120-L135)). | | Ticket issuance |
| CJ-03 | **P2** | `client` | `/home` | 1. Navigate back to `/home`. | Prominent banner displays: "VOTRE FILE EST EN COURS: A-001 · 1er · Clinique Al Amal" ([App.tsx:95](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L95)). | | Live tracking |
| CJ-04 | **P2** | `client` | `/establishment/clinic` | 1. Try to click "Prendre un ticket" again in the same queue. | Red error alert appears: `"Vous avez déjà un ticket dans cette file."` ([App.tsx:46](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L46) & [QueueService.java:196](file:///c:/Users/Destock-afric/final-version/SafeOps-/backend/queue-service/src/main/java/ma/ensa/queueservice/domain/QueueService.java#L196)). | | Single active ticket rule |
| CJ-05 | **P1** | `client` | `/tickets` | 1. On active ticket card, click "Annuler mon ticket". | Ticket is cancelled. Status badge changes to "Annulé", banner disappears from `/home` ([App.tsx:126](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L126)). | | Client cancellation |
| CJ-06 | **P1** | `client` | `/establishment/clinic` | 1. Switch to tab "Rendez-vous".<br>2. Pick a future date/time, choose reason (e.g. "Consultation").<br>3. Click "Confirmer le rendez-vous". | Appointment booked. Card appears on `/appointments` with green pill "À venir" ([App.tsx:201](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L201)). | | Appointment booking |
| CJ-07 | **P2** | `client` | `/appointments` | 1. Click on the booked appointment.<br>2. In the drawer/modal, click "Annuler le rendez-vous". | Appointment status changes to "Annulé" (gray pill) ([App.tsx:201](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L201)). | | Appointment cancellation |
| CJ-08 | **P2** | `client` | `/profile` | 1. Navigate to `/profile`.<br>2. Toggle SMS/Email notifications or change advance notice minutes.<br>3. Click "Enregistrer les préférences". | Success notice appears; reload confirms saved preferences ([ProfileNotificationController.java:38-41](file:///c:/Users/Destock-afric/final-version/SafeOps-/backend/profile-notification-service/src/main/java/ma/ensa/profilenotificationservice/web/ProfileNotificationController.java#L38-L41)). | | User preferences |

---

## D. Staff Journey (Account: `agent`)

| ID | Priority | Account | URL / Page | Steps (Click by Click) | Expected Result | Status | Notes |
|---|---|---|---|---|---|---|---|
| SJ-01 | **P1** | `agent` | `/tenant` | 1. Log in as `agent`.<br>2. Navigate to `/tenant`. | Staff shell loads. Top bar displays "Clinique Al Amal". Sidebar shows only 3 tabs: **Tableau de bord**, **Guichet**, **Rendez-vous** ([App.tsx:174](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L174)). | | Staff navigation scoping |
| SJ-02 | **P1** | `agent` | `/tenant` (Guichet) | 1. Click on "Guichet" tab.<br>2. Select queue "Consultation générale". | Counter status card shows "Guichet 1" and current state ([App.tsx:197](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L197)). | | Counter view |
| SJ-03 | **P1** | `agent` | `/tenant` (Guichet) | 1. If closed, click "Ouvrir le guichet". | Button switches to "Fermer le guichet" (`kind="light"`), green light indicator turns on, pill displays "En service" ([App.tsx:197](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L197)). | | Open queue |
| SJ-04 | **P1** | `agent` | `/tenant` (Guichet) | 1. When a client ticket is waiting, click "Appeler le suivant" (or "Appeler A-001"). | Current customer card updates: shows ticket code, client initials, and "Appelé à [time]" ([App.tsx:199](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L199)). | | Call next |
| SJ-05 | **P1** | `agent` | `/tenant` (Guichet) | 1. Click "Servi" on called ticket. | Ticket status updates to `SERVED`. Counter displays "Personne au guichet" and shows next waiting customer ([App.tsx:199](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L199)). | | Serve ticket |
| SJ-06 | **P2** | `agent` | `/tenant` (Guichet) | 1. Call a customer.<br>2. Click "Absent". | Ticket status transitions to `NO_SHOW`. Customer is removed from counter ([App.tsx:199](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L199)). | | Mark no-show |
| SJ-07 | **P1** | `agent` | `/tenant` (Rendez-vous) | 1. Click on "Rendez-vous" tab. | Table lists appointments for **Clinique Al Amal only**. Filter bar shows count ([App.tsx:205-212](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L205-L212)). | | Tenant appointments |
| SJ-08 | **P2** | `agent` | `/tenant` (Rendez-vous) | 1. Click on a booked appointment row.<br>2. In side drawer, click "Marquer servi" or "Marquer absent". | Status updates immediately in table to "Terminé" or "Absent" ([App.tsx:212](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L212)). | | Staff appointment action |

---

## E. Tenant Isolation (Bidirectional & Security Guards)

| ID | Priority | Account | URL / Page | Steps (Click by Click) | Expected Result | Status | Notes |
|---|---|---|---|---|---|---|---|
| TI-01 | **P1** | `agent` | `/tenant` | 1. Log in as `agent`.<br>2. Inspect site selector dropdown in sidebar. | Selector shows only "Clinique Al Amal". The dropdown is disabled (`disabled={sites.length<2}` in [App.tsx:177](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L177)). Cannot view Marrakech agency. | | Clinic isolation |
| TI-02 | **P1** | `agent-agency` | `/tenant` | 1. Log in as `agent-agency`.<br>2. Inspect site selector and Guichet. | Top bar shows "Agence Guéliz" (Marrakech). Queues shown are Queue 3 & 4. Zero access to Clinique Al Amal ([bootstrap.sh:319](file:///c:/Users/Destock-afric/final-version/SafeOps-/keycloak/bootstrap.sh#L319)). | | Agency isolation |
| TI-03 | **P1** | `client` | `/tenant` | 1. Log in as `client`.<br>2. Attempt to navigate directly to `/tenant`. | Caught by `RequireStaff`: displays AccessScreen titled **"Accès non autorisé"**, message: *"Votre compte n'a pas accès à l'espace établissement."* ([App.tsx:162](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L162)). | | Client rejection |
| TI-04 | **P1** | `agent-nosite` | `/tenant` | 1. Log in as `agent-nosite`.<br>2. Attempt to navigate to `/tenant`. | Has `agent` role but no group. Caught by `RequireStaff`: displays AccessScreen titled **"Aucun établissement associé"**, message: *"Votre compte agent n'est rattaché à aucun établissement."* ([App.tsx:163](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L163)). | | Fail-closed guard |
| TI-05 | **P1** | `admin` | DevTools Console | 1. Log in as `admin`.<br>2. In DevTools console, run:<br>`fetch('/api/staff/sites/agency/staff', {headers:{Authorization:'Bearer '+...}})` | Returns **HTTP 403 Forbidden**. Server-side rule: `admin` is scoped strictly to `/tenants/clinic`. Admin role does NOT bypass tenant boundary ([StaffController.java:43](file:///c:/Users/Destock-afric/final-version/SafeOps-/backend/staff-admin/src/main/java/ma/ensa/staffadmin/web/StaffController.java#L43)). | | Admin is not global bypass |

---

## F. Administrator Journey (Account: `admin`)

| ID | Priority | Account | URL / Page | Steps (Click by Click) | Expected Result | Status | Notes |
|---|---|---|---|---|---|---|---|
| AD-01 | **P1** | `admin` | `/tenant` | 1. Log in as `admin`.<br>2. Navigate to `/tenant`. | Admin sidebar renders **all 8 tabs**: Tableau de bord, Guichet, Rendez-vous, Sites, Files, Agents, Statistiques, Offre ([App.tsx:173](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L173)). | | Full admin navigation |
| AD-02 | **P1** | `admin` | `/tenant` (Agents) | 1. Click tab "Agents". | Calls staff-admin service. Table renders team members for Clinique Al Amal (e.g. Mehdi Karim, Lina Berrada) ([App.tsx:238-239](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L238-L239)). | | List staff |
| AD-03 | **P1** | `admin` | `/tenant` (Agents) | 1. Click "Ajouter un agent" (`data-testid="agents-invite"`).<br>2. Enter: Prénom: `Test`, Nom: `Agent`, Identifiant: `test.agent01`, Email: `test.agent01@tiko.test`.<br>3. Click "Créer le compte". | Modal closes; green card "COMPTE CRÉÉ" appears showing username and a Keycloak-generated **temporary password** ([App.tsx:237](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L237)). Account added to table. | | Staff invitation |
| AD-04 | **P2** | `admin` | `/tenant` (Agents) | 1. Click "Ajouter un agent" again.<br>2. Enter the same username `test.agent01`.<br>3. Submit. | Red alert appears: `"Ce nom d’utilisateur existe déjà."` ([App.tsx:232](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L232)). Duplicate rejected with HTTP 409. | | Duplicate user conflict |
| AD-05 | **P1** | `admin` | `/tenant` (Sites) | 1. Click tab "Sites".<br>2. On "Clinique Al Amal" card, click "Suspendre" (`data-testid="site-toggle-clinic"`). | Status pill switches to "Suspendu" (amber). Button changes to "Réactiver" ([App.tsx:264-265](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L264-L265)). | | Suspend establishment |
| AD-06 | **P1** | `client` | `/establishment/clinic` | 1. While clinic is suspended, log in as `client` in incognito window.<br>2. Try to click "Prendre un ticket". | Fails with HTTP 409 Conflict. Error message displayed: `"this establishment is suspended"` ([QueueService.java:190](file:///c:/Users/Destock-afric/final-version/SafeOps-/backend/queue-service/src/main/java/ma/ensa/queueservice/domain/QueueService.java#L190)). | | Suspension enforcement |
| AD-07 | **P1** | `admin` | `/tenant` (Sites) | 1. In admin window, click "Réactiver" on clinic card. | Status pill switches back to "Ouvert" (green). Clients can now take tickets again. | | Reactivate establishment |
| AD-08 | **P2** | `admin` | `/tenant` (Files) | 1. Click tab "Files".<br>2. Click "Créer une file".<br>3. Fill Nom: `Radiologie`, Préfixe: `RAD`, Durée: `10`, Guichet: `Guichet 3`.<br>4. Click "Enregistrer". | Queue created and immediately appears in table ([App.tsx:328-334](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L328-L334)). | | Queue CRUD (Create) |
| AD-09 | **P3** | `admin` | `/tenant` (Files) | 1. On "Radiologie" row, click delete icon.<br>2. Confirm deletion in dialog. | Queue deleted successfully (only permitted because 0 tickets were issued) ([App.tsx:336](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L336)). | | Queue CRUD (Delete) |
| AD-10 | **P3** | `admin` | `/tenant` (Files) | 1. Under "Horaires de la semaine", click edit icon (`data-testid="schedule-edit"`). | Schedule editor opens for Mon-Sun intervals ([App.tsx:325-327](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L325-L327)). | | **WIP, UNVERIFIED** |

---

## G. Mock & Prototype Screens (Do NOT Present as Real)

| Screen / Feature | Route / Component | Why it is Mock / Prototype | Exact Expected UI Behavior |
|---|---|---|---|
| **Tableau de bord Stats** | `/tenant` -> Tab `Tableau de bord` | Hardcoded numbers (14 clients, 37 servis, 11 min attente, 9 rdv) and SVG chart. | Displays an offline alert banner: *"Données de démonstration — Les chiffres ci-dessous ne proviennent pas encore de votre établissement."* ([App.tsx:358](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L358)). |
| **Console Fournisseur** | `/provider`, `/provider/*` | Platform SaaS management console is not yet implemented. | Displays AccessScreen: *"Console fournisseur non disponible — Cet espace n'est pas disponible dans cette version. Aucune donnée de démonstration n'est accessible ici."* ([App.tsx:166-168](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L166-L168)). |
| **Statistiques Établissement** | `/tenant` -> Tab `Statistiques` | Aggregated analytics backend not yet built. | Displays warning card: *"DONNÉES NON DISPONIBLES: Statistiques n'est pas disponible. Cette page n'est pas encore reliée aux données de votre établissement."* ([App.tsx:169-171](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L169-L171)). |
| **Offre Établissement** | `/tenant` -> Tab `Offre` | Commercial plan / subscription billing engine not built. | Displays warning card: *"DONNÉES NON DISPONIBLES: Offre n'est pas disponible. Cette page n'est pas encore reliée aux données de votre établissement."* ([App.tsx:169-171](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L169-L171)). |
| **Décisions Ouvertes** | `/decisions` | Static product design notes. | Read-only list of 4 product hypotheses to validate ([App.tsx:393](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L393)). |

---

## H. Documented Known Gaps (Not Bugs)

These behaviors are documented design decisions and must **not** be counted as test failures:

1. **Appointments Still Bookable on Suspended Establishment**:
   - *Citation*: [docs/known-gaps.md:1-14](file:///c:/Users/Destock-afric/final-version/SafeOps-/docs/known-gaps.md#L1-L14)
   - *Behavior*: Suspending an establishment halts new tickets with HTTP 409, but `appointment-service` does not yet consult `queue-service` synchronously. Appointments can still be scheduled. Deferred to Slice 3 (service-to-service auth).
2. **No SMS / Email External Delivery**:
   - *Citation*: [README.md:89-90](file:///c:/Users/Destock-afric/final-version/SafeOps-/README.md#L89-L90)
   - *Behavior*: Notification creation records rows in PostgreSQL; external SMS or SMTP provider gateways are not integrated.
3. **No Automated Queue Hours Scheduler**:
   - *Citation*: [backend/queue-service/src/main/java/ma/ensa/queueservice/domain/WeeklyHours.java](file:///c:/Users/Destock-afric/final-version/SafeOps-/backend/queue-service/src/main/java/ma/ensa/queueservice/domain/WeeklyHours.java)
   - *Behavior*: Weekly hours are stored and editable in the UI, but automatic cron jobs opening/closing queues dynamically are not active (WIP branch).
4. **Staff Invitations Display Password Once (No Email)**:
   - *Citation*: [docs/staff-admin.md:61-62](file:///c:/Users/Destock-afric/final-version/SafeOps-/docs/staff-admin.md#L61-L62)
   - *Behavior*: The temporary password is shown once in the admin UI. Keycloak does not send an automated invitation email.
5. **Kubernetes Staff-Admin Manifest Absence**:
   - *Citation*: [k8s/README.md:119-125](file:///c:/Users/Destock-afric/final-version/SafeOps-/k8s/README.md#L119-L125)
   - *Behavior*: Manifests are absent in `k8s/` (scheduled for Slice 5); running locally in Docker Compose is fully supported.

---

## I. Browser DevTools Verification & Negative Checks

### DevTools Network Inspection Steps
1. Press `F12` and open the **Network** tab in your browser.
2. Filter requests by `Fetch/XHR`.
3. Perform any action (e.g. click "Actualiser" on `/home`).
4. Select the request to `/api/tickets/me` or `/api/establishments`.
5. **Verify Request Headers**:
   - `Request URL`: Must point to `http://localhost:13001/api/...` (proxied by Nginx) or gateway port `19888`.
   - `Authorization`: Must start with `Bearer eyJ...` (valid RS256 JWT minted by Keycloak).
   - Confirm no token values are leaked in query parameters or URL paths.

### 3 In-Browser Negative Security Checks

1. **Client URL Tampering on Tenant Area**:
   - *Action*: While logged in as `client`, manually type `http://localhost:13001/tenant` in the URL bar.
   - *Expected Result*: Blocked client-side by `RequireStaff` ([App.tsx:162](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L162)) and server-side with HTTP 403 Forbidden on any `/api/staff` or `/api/queues/*/counter` request.
2. **Accessing Another User's Ticket ID**:
   - *Action*: Open DevTools console as `client` and execute:
     ```javascript
     fetch('/api/tickets/00000000-0000-0000-0000-000000000000', {
       headers: { Authorization: 'Bearer ' + (await window.__KEYCLOAK_TOKEN__ || '') }
     }).then(r => console.log('Status:', r.status));
     ```
   - *Expected Result*: Returns **404 Not Found** (or 403 Forbidden). Ownership check prevents probing random ticket IDs.
3. **Cross-Tenant Queue Calling**:
   - *Action*: While logged in as `agent` (clinic agent), attempt to open or call Marrakech queue `3`:
     ```javascript
     fetch('/api/queues/3/call-next', { method: 'POST' }).then(r => console.log(r.status));
     ```
   - *Expected Result*: Returns **403 Forbidden** (`"no access to this establishment"`).

---

## J. Test Data Cleanup (Without `docker down -v`)

To clean up data created during manual testing without destroying database volumes:

1. **Clean up Active Tickets**:
   - In `/tenant` (Guichet): Call and click "Servi" on any waiting tickets.
   - Or as `client` on `/tickets`: Click "Annuler mon ticket" on any active ticket.
2. **Clean up Appointments**:
   - As `client` on `/appointments`: Click the appointment and click "Annuler le rendez-vous".
   - Or in `/tenant` (Rendez-vous): Click the appointment in the table and click "Marquer servi" or "Marquer absent".
3. **Delete Test Queues**:
   - In `/tenant` (Files): Any newly created queue with 0 tickets can be deleted by clicking the trash icon.
4. **Reactivate Suspended Sites**:
   - In `/tenant` (Sites): Ensure "Clinique Al Amal" has status "Ouvert" (click "Réactiver" if left suspended).
5. **Automated E2E Cleanup Script Reference** ([e2e/cleanup.sh](file:///c:/Users/Destock-afric/final-version/SafeOps-/e2e/cleanup.sh)):
   - *How it works*: Inspects recorded ticket IDs in `e2e/test-results/created-tickets.txt` and user IDs in `created-users.txt`.
   - Uses `psql` to delete test tickets and recalculate `last_number` on `service_queue`.
   - Uses Keycloak `kcadm.sh` to remove newly invited test accounts.
   - Automatically executes: `UPDATE establishment SET active = true WHERE active = false;`.

---

## 5-Minute Smoke Subset (P1 Priority Only)

Run these 5 quick tests before any team demonstration to confirm the stack is healthy:

1. **AU-01**: Log in as `client` (`Sara Benali`) at `http://localhost:13001/login` -> Verify `/home` loads with "Bonjour Sara".
2. **CJ-02**: Take a ticket at Clinique Al Amal -> Confirm ticket code (e.g. `A-001`) appears with live tracking.
3. **SJ-01 & SJ-04**: Open an incognito window, log in as `agent` (`Mehdi Karim`) -> Go to `/tenant` -> "Guichet" -> Open counter -> Click "Appeler le suivant" -> Confirm `A-001` is called.
4. **SJ-05**: Click "Servi" -> Confirm ticket is resolved.
5. **TI-03**: In the `client` window, navigate to `/tenant` -> Confirm access is blocked with "Accès non autorisé".

---

## 10-Minute Team Demo Path (Presentation Script)

Follow this narrative script when presenting SafeOps- (Tiko) to your team:

### Step 1: The Public Landing & Value Proposition (1 min)
- Open `http://localhost:13001/`.
- Show the responsive landing page: value proposition ("Fini la file. Gardez votre place."), social proof counter, and pricing offers.

### Step 2: Client Authentication via Keycloak OIDC (1 min)
- Click "Connexion" -> Show the Keycloak redirect.
- Explain the security architecture: Authorization Code flow with **PKCE (S256)**, realm roles (`client`), and no client secrets in frontend code.
- Sign in as `client`. Show personalized greeting and nearby establishments.

### Step 3: Taking a Ticket & Live Tracking (2 min)
- Select **Clinique Al Amal**.
- Select "Consultation générale" and click "Prendre un ticket".
- Show the live ticket card (`A-001`): real-time position tracking and estimated wait calculation.
- Attempt to take a second ticket in the same queue: demonstrate the duplicate prevention rule (`409 Conflict: "Vous avez déjà un ticket dans cette file."`).

### Step 4: The Counter Agent Workspace (2 min)
- Open a second browser profile / incognito window.
- Navigate to `/tenant` and log in as `agent` (`Mehdi Karim`).
- Point out **Tenant Scoping**: the agent is automatically scoped to Casablanca ("Clinique Al Amal"); Agence Guéliz is completely inaccessible.
- Open Guichet: click "Appeler le suivant".
- Switch back to the client window: demonstrate the live status update changing to "Votre tour !".
- In the agent window, click "Servi".

### Step 5: Administrator Governance & Multi-Tenancy (2 min)
- Log out of the agent window, and sign in as `admin` (`Lina Berrada`).
- Show the 8 admin tabs.
- Navigate to **Agents**: demonstrate `staff-admin` integration. Click "Ajouter un agent" and create a new staff account; highlight the one-time temporary password.
- Navigate to **Sites**: demonstrate the "Suspendre" control. Suspend the clinic.
- In the client window, attempt to take a ticket: show the system fail-closed response (`409: "this establishment is suspended"`).
- Reactivate the clinic.

### Step 6: Architecture & Security Wrap-Up (2 min)
- Open DevTools Network tab.
- Explain how requests flow: Browser -> NGINX -> API Gateway (`:19888`) -> JWT validation via Keycloak JWKS (`tiko-api` audience) -> Internal microservices with `X-Auth-*` headers.
- Clarify current roadmap status: core queue & appointment journeys are real; `/provider` and analytics stats are marked as prototypes/mock.
