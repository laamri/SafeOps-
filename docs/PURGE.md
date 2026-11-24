# Purge of a cancelled organization

When an organization is cancelled, its data is kept for `platform.billing.purge-days` days
(`PLATFORM_PURGE_DAYS`, **90** by default), then the daily billing job (`platform.billing.daily-cron`,
every night) purges it. The purge spans the three services:

1. **platform-service** purges its own tables in one transaction, and in the same transaction writes
   an `OrganizationPurgeRequested` event to its outbox ([MESSAGING.md](MESSAGING.md)).
2. **queue-service** (`queue.purge`) and **appointment-service** (`appointment.purge`) receive it
   through RabbitMQ, purge the organization (row-level security: the `PURGE` context reaches that
   organization only) and answer `OrganizationPurged` with the number of rows deleted (counts only,
   no data).
3. platform-service writes each answer to the organization's audit log (`SERVICE_DATA_PURGED`).

A service that is down when the purge is asked purges when it comes back: the request waits in its
queue. A request delivered twice purges once (`processed_event`). The user accounts in Keycloak are
deleted once the platform purge is committed, and only those that belong to no other organization.

## What is deleted

| Service | Deleted |
|---|---|
| platform-service | `site`, `membership`, `membership_site`, `email_verification`, `signup_session` (signup secrets), `email_outbox` (e-mails with their addresses), `notification_log`, the organization's **published** events in `event_outbox` (an e-mail event holds an address), and the Keycloak accounts of its members (unless they belong to another organization) |
| queue-service | `ticket` (customer names, e-mails), `service_queue`, `weekly_hours`, `establishment`, published events in `event_outbox` |
| appointment-service | `appointment` (customer names, e-mails, phone numbers), published events in `event_outbox` |

## What is kept, and why

| Kept (platform-service) | What it holds | Why |
|---|---|---|
| `organization` | the id, type, plan and status; the **name is replaced** by "Organisation supprimée" | the invoices, payments and audit lines point to it |
| `subscription` | provider, cancellation date, `purged_at` | shows when and that the purge ran |
| `invoice`, `payment`, `payment_invoice` | numbers, amounts, dates, provider reference (no card data: the card never reaches Tiko) | accounting: invoices must be kept (legal retention) |
| `webhook_event` | provider event id, type, outcome | proof of what the payment provider sent, idempotency |
| `status_history` | the organization's status changes | accounting and disputes |
| `audit_log` | who did what, when. **`actor` is the staff member's e-mail address** (or *Plateforme*, *Tâche quotidienne*), and it stays after the purge even though the account is deleted; `detail` holds queue names, ticket codes, periods, never a customer | the audit trail, including `ORG_PURGED` and the two `SERVICE_DATA_PURGED` lines that prove the purge |
| `support_grant` | provider-staff access windows | audit of who could see the organization |
| `processed_event` (all services) | event ids only | duplicate protection |

Events not yet published at the time of the purge stay in the outbox until the relay sends them, and
published events are deleted by the relay after a day in any case (`tiko.messaging.outbox-retention`).

## Verified on the real stack (phase 3, step 7)

A clinic created by a real signup, with a site, 1 admin, 2 tickets (with customer names), 1
appointment (with a customer e-mail), 2 e-mails, 1 invoice and 1 payment, was cancelled with a
cancellation date 91 days back; the daily job (run every minute for the check) purged it:

| | Before | After |
|---|---|---|
| platform: sites, members, e-mails | 1, 1, 2 | 0, 0, 0 |
| platform: e-mail verification, signup session | present (the first attempt failed on them, see below) | 0, 0 |
| platform: invoices, payments, status history, subscription, webhook events | 1, 1, 1, 1, 1 | **kept**: 1, 1, 1, 1 (`purged_at` set), 1 |
| platform: organization name | Clinique Test 2D | Organisation supprimée |
| queue-service: queues, tickets (with names) | 1, 2 (2) | 0, 0 (0) |
| appointment-service: appointments (with e-mail) | 1 (1) | 0 (0) |
| Keycloak account of the admin | 1 | 0 |
| audit log | 6 lines | 9 lines: `ORG_PURGED` "1 account(s)", `SERVICE_DATA_PURGED` "queue-service: queues 1, tickets 2", `SERVICE_DATA_PURGED` "appointment-service: appointments 1" |
| outboxes | e-mail events | only `OrganizationPurgeRequested` (platform) and the two `OrganizationPurged` answers, published, no address |

The first attempt found a bug present since phase 2B: an organization created by a real signup
could not be purged (row-level security hid its e-mail verification and signup session from the
purge, then the membership delete failed on a foreign key; nor could the purge delete published
outbox rows). Fixed by migrations platform V10, queue V8, appointment V7; covered by `PurgeTest`
(platform) and the purge tests of `PublicQueueTest` and `AppointmentStandingTest`.

## Decision: staff e-mails stay in the audit log

The audit log keeps the e-mail addresses of the organization's staff after the purge (the `actor`
of each line). That is staff data, not customer data, and the audit trail must name who acted, so
it is kept on purpose (decided 2026-11-24). If that changes, the purge can replace `actor` by a
pseudonym (e.g. `membre-1`) in that organization's lines.
