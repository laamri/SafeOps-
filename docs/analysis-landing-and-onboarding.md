# Tiko Landing Page & Visitor-to-Customer Journey Analysis

> **Context**: Analysis of the public landing page (`/`) and the onboarding funnel for SafeOps- / Tiko as a prospective B2B multi-tenant SaaS for Moroccan clinics and administrative agencies.  
> **Branch**: `wip/step19-weekly-hours-unverified`  
> **Source files analyzed**: [frontend/src/App.tsx](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx), [frontend/src/auth.tsx](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/auth.tsx), [frontend/src/workspace.css](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/workspace.css), [keycloak/bootstrap.sh](file:///c:/Users/Destock-afric/final-version/SafeOps-/keycloak/bootstrap.sh), [backend/queue-service/src/main/resources/db/migration/V1__baseline.sql](file:///c:/Users/Destock-afric/final-version/SafeOps-/backend/queue-service/src/main/resources/db/migration/V1__baseline.sql).

---

## 1. Landing Page Section Inventory

The landing page component is implemented in [frontend/src/App.tsx:59-73](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L59-L73) (`Landing()`).

| Section | Title / Content Excerpt | Purpose | Elements & Destinations (file:line) | Type |
|---|---|---|---|---|
| **Header / Navbar** | Brand logo `tiko.` + in-page links | Main navigation & entry to auth | - `#fonctionnalites`, `#etablissements`, `#tarifs`, `#contact` ([App.tsx:61](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L61))<br>- `<Link href="/login">Connexion</Link>` ([App.tsx:61](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L61))<br>- `<Link href="/login">Essayer Tiko</Link>` ([App.tsx:61](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L61))<br>- `<button className="mobile-menu">` (no handler) ([App.tsx:61](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L61)) | **STATIC** (nav)<br>**STATIC** (dead mobile button)<br>**REAL** (auth links) |
| **Hero Section** | *"Fini la file. Gardez votre place."* | Value proposition & primary CTA | - `<Link href="/login">Créer un compte</Link>` ([App.tsx:63](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L63))<br>- `<a href="#fonctionnalites">Voir la démo</a>` ([App.tsx:63](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L63))<br>- Avatar stack (`SB`, `MK`, `YA`, `+2k`) ([App.tsx:58](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L58))<br>- Counter: *"2 340 tickets pris aujourd'hui"* ([App.tsx:63](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L63)) | **STATIC** (texts)<br>**FAKE** (2 340 tickets counter)<br>**FAKE** (avatar initials)<br>**REAL** (login link) |
| **Hero Mock Phone** | Ticket preview `A-042`, Clinique Al Amal, 4e, 12 min | Visual product illustration | - Card *"Votre position: 4e dans la file"* ([App.tsx:64](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L64))<br>- Card *"Attente estimée: 12 min"* ([App.tsx:64](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L64))<br>- Simulated phone SVG chart ([App.tsx:64](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L64)) | **FAKE** (hardcoded mock data & static SVG chart) |
| **Steps ("Fonctionnalités")** | *"SIMPLE COMME BONJOUR: Trois étapes. Et votre temps revient."* | 3-step visitor workflow explanation | - 01 Prenez un ticket<br>- 02 Suivez en direct<br>- 03 Soyez prévenu ([App.tsx:67](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L67)) | **STATIC** (marketing copy) |
| **Établissements** | *"POUR LES ÉTABLISSEMENTS: Moins de file. Plus d'attention."* | B2B appeal to clinic & agency managers | - `<Link href="/tenant">Demander une démo</Link>` ([App.tsx:68](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L68))<br>- Badges: *"File active 14"*, *"Ticket servi"*, *"Flux maîtrisé"* ([App.tsx:68](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L68)) | **STATIC** (texts)<br>**FAKE** (14 active queue badge)<br>**MISDIRECTED** (links to `/tenant`) |
| **Tarifs (Pricing)** | *"UNE OFFRE À VOTRE MESURE: Grandir, sans surprise."* | Commercial tier presentation | - Offre 1 / Offre 2 / Offre 3 ([App.tsx:69](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L69))<br>- Price: *"à définir / mois"* ([App.tsx:69](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L69))<br>- `<Link href="/tenant">Parlons-en</Link>` (on all 3 cards) ([App.tsx:69](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L69)) | **STATIC** (placeholder tiers)<br>**MISDIRECTED** (links to `/tenant`) |
| **CTA Band ("Contact")** | *"LE TEMPS D'ESSAYER: Votre prochaine file commence sans attendre."* | Bottom conversion band | - `<Link href="/login">Créer un compte</Link>` ([App.tsx:70](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L70))<br>- `<Link href="/tenant">Demander une démo</Link>` ([App.tsx:70](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L70)) | **STATIC** (texts)<br>**MISDIRECTED** (`/tenant` rejects visitors) |
| **Footer** | Copyright © 2026 Tiko | Secondary links & branding | - Anchors `#fonctionnalites`, `#tarifs` ([App.tsx:71](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L71))<br>- `<Link href="/provider">Console fournisseur</Link>` ([App.tsx:71](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L71)) | **STATIC** (anchors)<br>**DISABLED** (`/provider` shows unavailable screen) |

---

## 2. Inventory of Offers, Plans & Pricing

### Where Plans Appear in Code

1. **Landing Page Pricing** ([App.tsx:69](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L69)):
   - **Offre 1**: Description *"L’essentiel pour démarrer."*, Price *"à définir / mois"*. Features: Tickets à distance, Gestion des rendez-vous, Suivi de l'activité.
   - **Offre 2 (Featured)**: Description *"Pour une activité qui grandit."*, Price *"à définir / mois"*. Identical feature list.
   - **Offre 3**: Description *"Pour plusieurs sites."*, Price *"à définir / mois"*. Identical feature list.
2. **Tenant Space "Offre" Tab** ([App.tsx:364](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L364) & [369](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L369)):
   - In production mode (`showMockAdminPages=false`), tab displays `<NonDisponible page="Offre"/>`: *"Cette page n'est pas encore reliée aux données de votre établissement. Les données de démonstration ont été retirées."*
   - In prototype code, displays hardcoded quotas: *"Utilisateurs: à définir"*, *"Files: à définir"*, *"Tickets par mois: à définir"*.
3. **Provider Console** ([App.tsx:14-18](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L14-L18) & [389](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L389)):
   - Hardcoded in JS array: `plan: 'Offre 1'`, `plan: 'Offre 2'`.
4. **Backend Services & Database Migrations**:
   - Comprehensive code search (`grep -iE "plan|offer|pricing|subscription|billing|tarif" backend/ db/`): **ZERO results**.
   - **Findings**: There is **no database table, column, Java entity, DTO, or REST controller** for plans, subscriptions, or prices. Plans exist strictly as static text in frontend templates.

---

## 3. Step-by-Step Visitor & Customer Journey

```mermaid
flowchart TD
    Visitor[Unregistered B2B Visitor]

    subgraph CurrentLanding[Current Landing Page CTAs]
        CTA_Login["Connexion / Essayer Tiko"]
        CTA_Register["Créer un compte"]
        CTA_Demo["Voir la démo"]
        CTA_TenantDemo["Demander une démo / Parlons-en"]
    end

    subgraph Destinations[Where CTAs Actually Go]
        AuthRoute["Route: /login"]
        KeycloakReg["Keycloak Self-Registration"]
        KeycloakRole["Assigned Role: client (Visitor)"]
        ScrollSteps["In-page Scroll (#fonctionnalites)"]
        TenantRoute["Route: /tenant"]
        StaffGuard["RequireStaff Guard"]
        DeniedScreen["AccessScreen: 'Accès non autorisé'"]
    end

    Visitor --> CTA_Login
    Visitor --> CTA_Register
    Visitor --> CTA_Demo
    Visitor --> CTA_TenantDemo

    CTA_Login --> AuthRoute
    CTA_Register --> AuthRoute --> KeycloakReg --> KeycloakRole
    CTA_Demo --> ScrollSteps
    CTA_TenantDemo --> TenantRoute --> StaffGuard --> DeniedScreen
```

### Trace of Every Action

1. **"Connexion" & "Essayer Tiko"** (`/login`):
   - Opens `AuthPage` ([App.tsx:75-80](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L75-L80)). Clicking "Se connecter" redirects to Keycloak OAuth2 PKCE login. Existing test users can log in.
2. **"Créer un compte"** (`/login` -> Keycloak `register()`):
   - Redirects to Keycloak self-registration.
   - **What actually happens**: In [keycloak/bootstrap.sh:220-221](file:///c:/Users/Destock-afric/final-version/SafeOps-/keycloak/bootstrap.sh#L220-L221), newly registered users receive the role **`client`** and **zero tenant groups**.
   - **Result**: The user is created as an **individual patient/client**, NOT as an establishment manager. They are redirected to `/home` and have zero access to establishment creation.
3. **"Voir la démo"** (`#fonctionnalites`):
   - Pure HTML anchor scroll. Moves down to the 3-step text cards. No live sandbox or interactive walkthrough exists.
4. **"Demander une démo" & "Parlons-en"** (`/tenant`):
   - If anonymous: redirects to Keycloak login.
   - If signed in as newly registered user: `RequireStaff` ([App.tsx:162](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L162)) blocks the user: **"Accès non autorisé: Votre compte n'a pas accès à l'espace établissement."**
   - **Result**: A prospective clinic manager encounters a dead end with no lead capture form.

### SaaS Onboarding Status Matrix

| Capability | Status in Code | Evidence |
|---|---|---|
| Self-service establishment registration | **NOT BUILT** | No endpoint in `queue-service` or `staff-admin` to create a new tenant. |
| Tenant provisioning workflow | **NOT BUILT** | Tenants exist only via SQL seed script (`db/init.sh`, `V1__baseline.sql`) and Keycloak group scripting (`bootstrap.sh:307-310`). |
| Offer selection & quota checkout | **NOT BUILT** | No state machine or checkout flow. |
| Payment integration (Stripe, CMI, etc.) | **NOT BUILT** | Zero payment libraries or gateway configs. |
| Automated onboarding wizard | **NOT BUILT** | An admin wizard exists only inside unreachable `Provider()` mock component ([App.tsx:393](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L393)). |

---

## 4. Gap Analysis for a Decision-Maker (Clinic / Agency Director)

| Decision Factor | Status | Gap Description & Current Deficiency |
|---|---|---|
| **Service Description** | **WEAK** | The page copy focuses almost entirely on visitor pain points (*"Gardez votre place"*). Business benefits (reducing counter chaos, improving agent efficiency, waiting room optimization) receive only 2 sentences in the establishment block. |
| **Establishment-Specific Features** | **MISSING** | No distinction between a medical clinic (consultation rooms, patient confidentiality, doctor scheduling) and a public agency (high-volume ticket queues, document collection). |
| **Operational Workflow for Staff** | **MISSING** | The 3 steps explain the client journey only. There is no explanation of what equipment is required (e.g. tablet, TV display screen, thermal ticket printer) or how agents operate the Guichet. |
| **Transparent Pricing & Quotas** | **MISSING** | Every plan card lists *"à définir / mois"*. The feature bullets across all 3 tiers are 100% identical. A decision-maker cannot determine differences in ticket volumes, multi-site support, or user seats. |
| **Security & Privacy (CNDP / Medical Data)** | **MISSING** | In Morocco, medical and administrative data are regulated under Law 09-08 (CNDP). The landing page has zero security mentions, no reassurance on tenant data isolation, and no compliance statements. |
| **Frequently Asked Questions (FAQ)** | **MISSING** | Zero FAQ section covering setup timelines, offline contingencies, hardware compatibility, or cancellation terms. |
| **Contact / Lead Capture Form** | **MISSING** | The `#contact` section contains no form, no phone number, no WhatsApp link, and no email address. The CTA buttons link directly into the protected staff portal. |
| **Trust Signals & Social Proof** | **WEAK** | The "2 340 tickets" counter and "SB, MK, YA" avatar stack are hardcoded static elements. There are no client logos, clinic testimonials, or partner badges. |
| **Clear Onboarding Roadmap** | **MISSING** | Does not explain how an establishment gets started (e.g., *1. Request demo -> 2. Guided setup -> 3. Staff training -> 4. Live in 48 hours*). |

---

## 5. Technical & UX Observations

### 1. Prototype & Demo Wording Remaining on Public Pages
- [App.tsx:63](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L63): Button label *"Voir la démo"*.
- [App.tsx:68](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L68) & [70](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L70): Button label *"Demander une démo"*.
- [App.tsx:393](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L393): Eyebrow *"TIKO · PROTOTYPE"* on `/decisions` page.

### 2. Mobile Navigation Bug
- In [frontend/src/workspace.css:5](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/workspace.css#L5), the responsive breakpoint `@media(max-width:767px)` hides all navbar links and buttons (`.landing-nav-links, .landing-actions { display: none }`) and displays `.mobile-menu`.
- In [frontend/src/App.tsx:61](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L61), `<button aria-label="Ouvrir menu" className="mobile-menu"><Menu size={22}/></button>` has **no `onClick` handler and renders no dropdown menu**. As a result, mobile visitors have **no way to access the navigation links or login button from the top bar**.

### 3. Discrepancy Between Marketing Promises and System Reality
- **Notification Channels**: The landing page promises *"On vous alerte dès que votre tour approche. Juste le temps de venir."* ([App.tsx:67](file:///c:/Users/Destock-afric/final-version/SafeOps-/frontend/src/App.tsx#L67)). In reality, SMS and WhatsApp delivery are not connected; notifications are only saved to the PostgreSQL database table ([README.md:89-90](file:///c:/Users/Destock-afric/final-version/SafeOps-/README.md#L89-L90)).
- **Real-Time Technology**: The landing page advertises *"Votre position évolue en temps réel"*. In reality, the frontend uses simple client-side HTTP polling (`setInterval` every 5 seconds), not WebSockets or Server-Sent Events.
- **Conversion Dead Ends**: Every CTA targeted at businesses ("Demander une démo", "Parlons-en") redirects to `/tenant`, resulting in an authorization denial rather than a lead capture.
