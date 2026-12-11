# Tiko

Tiko is a multi-organization queue and appointment platform. An organization (a clinic, an
agency, a counter) signs up, pays, and runs its sites, team and queues. Every business call goes
through the api-gateway; no service trusts an `X-Auth-*` header that the gateway did not sign.

```text
                         ┌──────────────── edge network ─────────────────┐
browser ──► frontend :3000 ──/api──► api-gateway :8888                   │
   │                                    │  verifies the token, asks the   │
   │                                    │  platform for the membership,   │
   │                                    │  signs the caller context       │
   │                                    ├── organization-service :8085 ──────┐│
   │                                    ├── queue-service :8081 ─────────┤│
   │                                    └── appointment-service :8082 ───┘│
   └──────────────► Keycloak :8080 ◄──────────────────────────────────────┘
                                         backend network
                                                │
                                        PostgreSQL :5432
                                 ┌──────────────┼───────────────┐
                              platform        queue         appointments
```

- **Keycloak** (one realm `tiko`) identifies citizens and staff. Citizens can self-register. Staff accounts are
  created by organization-service (signup, staff invitations).
- **organization-service** owns organizations, sites and memberships (role + explicit sites per
  user and organization), the plan table, signup and e-mail verification.
- **api-gateway** strips every incoming `X-Auth-*` header, verifies the bearer token, resolves the
  caller's organization, role and sites from organization-service, and forwards them signed
  (HMAC-SHA256 over the context, method, path and time; 30 s validity).
- **Isolation is central**: every service verifies the signature (shared `backend/tiko-context`
  library) and sets the caller's organization, role and sites on each database connection;
  PostgreSQL row-level security (FORCE, non-superuser roles) filters every query. No query
  carries its own organization check. An endpoint-discovery test per service attacks every
  endpoint across organizations and sites, and fails the build when an endpoint has no case.

## Run locally (one command)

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

The system starts **empty**: no organization, no user, no ticket. Open
http://localhost:3000/signup to create the first organization and its administrator. The
Keycloak console is at http://localhost:8080/admin (`KC_ADMIN` / `KC_ADMIN_PASSWORD` from `.env`).

Ports are set in `.env` (`FRONTEND_PORT`, `GATEWAY_PORT`, `KEYCLOAK_PORT`), or for one run in the
shell, which wins over `.env`. Only those three are published, on loopback; PostgreSQL and the
services stay on the backend network (`docker-compose.debug.yml` publishes them for debugging).

Smoke test of the running stack (empty start, forged headers refused through the gateway and
straight at each service, signup through the gateway):

```sh
bash scripts/smoke.sh            # on a fresh stack
bash scripts/smoke.sh --not-fresh
```

### Citizen bookings and arrival

The citizen area uses Keycloak sign-in and self-registration. A signed citizen context has no
organization or staff permissions. Appointments booked from a citizen session are tied to its
Keycloak subject. The citizen can see, cancel and check in for their own appointments in the
account. Guest bookings continue to use their private links.

- In **Sites**, a manager sets the weekly appointment hours in Casablanca time. Each queue
  offers one appointment per 30-minute slot within those hours for the next 30 days.
- In **Queues**, the public link and QR code open the walk-in queue. The same page offers
  appointment booking. The confirmation page is a private link to keep for cancellation or arrival.
- In **Counter**, an agent opens the queue and displays its rotating appointment QR code.
  The citizen scans it and pastes their private booking link within 15 minutes of the appointment.
  A repeated check-in retrieves the same ticket. An agent calls the first waiting ticket and
  starts and completes each service. Completing a service calls the next ticket when the queue
  is open. The citizen may confirm departure on the ticket page.
- In Docker Compose, booking confirmations, call notices and completion notices are written
  in the same database transaction as the business action. The producers relay them to RabbitMQ
  and `notification-service` submits them to the organization e-mail sender with a delivery ID.
  Broker failures leave events in the producers' outboxes. Failed deliveries that exhaust the
  consumer's retries go to `tiko.notification.email.failed`. The local e-mail sender stores messages
  in the organization's simulated e-mail outbox.
- The public ticket API and post-check-in ticket issuance go through ticket-service. Queue-service
  keeps authoritative ticket state and counter transitions in the same PostgreSQL transaction.
- Public wait times use the internal estimation service. It receives queue counts and service timing,
  without citizen data. The queue falls back to the same local calculation on timeout or outage.
- QR codes contain the current web origin, so a phone needs an origin it can reach.

### Billing, statuses, and what is still simulated

- **One status** per organization (`PENDING_PAYMENT`, `ACTIVE`, `PAST_DUE`, `SUSPENDED` with
  `UNPAID`/`MANUAL`, `CANCELLED`), changed only by the platform through one state machine
  (`StatusMachine`, one table of allowed transitions). A database trigger refuses any change of
  status, plan or due date outside the platform's own context. A refused transition is audited
  with the code `TRANSITION_REFUSED`.
- **Calendar** (Africa/Casablanca, one injectable `Clock`): first month pro rata, then the full
  month on the 1st (D); warning e-mail on D-2; `PAST_DUE` on D (full access, banner);
  `SUSPENDED/UNPAID` on D+3; a payment reactivates an UNPAID suspension at once; a MANUAL one is
  lifted by a SUPER_ADMIN only. Cancellation takes effect at the period end; data is purged 90
  days later (`PLATFORM_PURGE_DAYS`), invoices kept. The daily job runs at 00:05.
- **Payments**: `PaymentProvider` with a **fake provider** (default, no keys needed: its checkout
  page in the web app says SIMULATED, and it signs the same event Stripe would send) and
  **Stripe in TEST mode only** (see below). The organization becomes ACTIVE only when the signed
  webhook arrives, never because the browser comes back from the payment page.
- **E-mail**: still simulated: every message (signup, D-2, late, suspended, reactivated,
  cancelled) lands in the platform's `email_outbox`. A real sender replaces `OutboxEmailSender`
  behind `EmailSender`.
- **Plan prices are not decided** (`NULL` in the plan table): invoices say "to be confirmed".
  To try Stripe, set `PLATFORM_PROVISIONAL_PRICES` in `.env`.
- **Customer pages** (QR code, ticket, booking) and the **platform console** screens still run on
  the in-memory prototype store and are labelled PROTOTYPE. Their backend exists for tickets
  (`/api/public/**`) and for the provider (`/api/platform/admin/**`); the screens come later.

### Stripe in test mode

You create the keys yourself; they go in `.env` (git-ignored), never in the repository:

1. In the Stripe Dashboard, switch to **Test mode**, then Developers > API keys: copy the
   **Secret key** (`sk_test_...`) into `STRIPE_SECRET_KEY`. A live key (`sk_live_`) is refused
   at startup.
2. Install the Stripe CLI and forward the events to the gateway (port `GATEWAY_PORT`):

   ```sh
   stripe login
   stripe listen --forward-to localhost:8888/api/platform/webhooks/stripe
   ```

   It prints a signing secret (`whsec_...`): put it in `STRIPE_WEBHOOK_SECRET`.
3. Give provisional prices, e.g. `PLATFORM_PROVISIONAL_PRICES=ESSENTIEL:19900,PRO:49900,MULTI_SITES:99900`.
4. Restart organization-service (`docker compose up -d organization-service`). Its log says
   `payment provider: STRIPE`.
5. Pay with Stripe's test card `4242 4242 4242 4242` (any future date, any CVC) on Stripe's page.

With both Stripe values empty, the fake provider is used (`payment provider: FAKE`).

### The provider's first SUPER_ADMIN

Once, with the stack running (no default password; the values stay in your shell):

```powershell
powershell -ExecutionPolicy Bypass -File scripts\create-super-admin.ps1
```

or `SUPER_ADMIN_EMAIL=... SUPER_ADMIN_PASSWORD=... scripts/create-super-admin.sh`. A second run
creates nothing. The provider API has no screen yet: `GET /api/platform/admin/organizations`,
`POST /api/platform/admin/organizations/{id}/suspend`, `/lift`, `/extend-grace`. It returns
organizations with status, plan and usage counters only, never a person's name or e-mail.

### Accounting (Odoo or other)

Not built. A connector would be a consumer of the platform's own billing facts, NOT a payment
provider: invoices are issued in `Invoices` (`invoice` table) and payments are applied in
`PaymentApplication` (`payment`, `payment_invoice`). The clean way is to publish
"invoice issued" / "payment applied" events from those two places (an outbox table read by the
connector), so accounting never changes a status and a slow ERP never blocks a webhook.

## API (through the gateway)

| Method | Path | Who |
|---|---|---|
| GET | `/api/platform/plans` | public |
| POST | `/api/platform/signup` | public: organization (PENDING_PAYMENT) + first ORG_ADMIN |
| POST | `/api/platform/signup/verify` | public, one-time e-mail token |
| GET | `/api/platform/signup/{id}`, `/{id}/emails` | the unfinished signup (`X-Signup-Token`) |
| POST | `/api/platform/signup/{id}/checkout` | the unfinished signup (`X-Signup-Token`): provider checkout |
| POST | `/api/platform/webhooks/{stripe\|fake}` | the payment provider, signature on the raw body |
| POST | `/api/platform/payments/fake/complete` | the fake provider's page (session reference) |
| GET | `/api/platform/billing`, `/billing/plan-change?plan=`, `/billing/downgrade-choice` | ORG_ADMIN |
| POST | `/api/platform/billing/checkout`, `/plan-change`, `/cancellation`, `/downgrade-choice` | ORG_ADMIN (allowed while suspended; the rules decide) |
| GET / POST | `/api/platform/admin/organizations`, `/{id}/suspend`, `/lift`, `/extend-grace` | SUPER_ADMIN (SUPPORT: read) |
| GET | `/api/platform/me` | any member |
| GET | `/api/platform/sites` | any member (their own sites) |
| POST / PUT | `/api/platform/sites`, `/sites/{id}` | ORG_ADMIN (plan site limit, branding module) |
| GET | `/api/platform/staff` | MANAGER (own sites), ORG_ADMIN |
| POST | `/api/platform/staff` | ORG_ADMIN: invitation with a temporary password |
| PUT | `/api/platform/staff/{id}/active` | ORG_ADMIN (one active ORG_ADMIN always kept) |
| GET / POST | `/api/queues?siteId=`, `/api/queues` | members of the site / MANAGER, ORG_ADMIN |
| PUT / DELETE | `/api/queues/{id}` | MANAGER, ORG_ADMIN |
| GET | `/api/queues/{id}/counter` | members of the site |
| POST / PUT | `/api/queues/{id}/call-next`, `/api/queues/{id}/status` | members of the site |
| POST | `/api/tickets/{id}/served`, `/api/tickets/{id}/no-show` | members of the site |
| GET / PUT | `/api/site-hours/{siteId}` | members of the site / MANAGER, ORG_ADMIN |
| GET | `/api/appointments?siteId=` | members of the site |
| POST | `/api/appointments` | members of the site (refused when the organization's REAL status is not ACTIVE/PAST_DUE) |
| POST | `/api/appointments/{id}/complete`, `/{id}/no-show` | members of the site |
| GET / POST | `/api/public/queues/{code}`, `/{code}/tickets` | customers (QR code), no account |
| GET / POST | `/api/public/tickets/{id}`, `/{id}/cancel` | customers (ticket id), no account |

Errors are `{"code": "...", "status": n}` with a stable code (`PLAN_LIMIT`, `MODULE_LOCKED`,
`LAST_ADMIN`, `EMAIL_TAKEN`, `ORG_NOT_ACTIVE`, ...). Schemas are owned by Flyway; migrations are
never edited once released.

## Keycloak setup

`keycloak/bootstrap.sh` runs in the one-shot `keycloak-init` container after Keycloak is healthy.
It converges the `tiko` realm (citizen self-registration, no role, no group, no user), the clients
`frontend` (public, PKCE S256), `tiko-backend` (the gateway) and `tiko-platform` (organization-service,
`view-users` + `manage-users` only), and the `tiko-api` audience. It writes each generated client
secret to the volume of the service that owns it. It is safe to rerun:

```sh
docker compose run --rm keycloak-init
```

## Frontend development server

With the stack running, start Vite from the frontend directory:

```sh
cd frontend
npm run dev
```

Open http://localhost:5173. Vite proxies `/api` requests to the gateway on port 8888.
