# Messaging

Tiko's services talk in two ways. **Everything a user waits for is synchronous** (REST through the
gateway). **What can happen a moment later goes through RabbitMQ**, written first to the sender's own
**transactional outbox**, so a broker outage never blocks a signup, a payment webhook or a ticket.

Code: `backend/tiko-messaging` (shared library). Broker: `rabbitmq` in docker-compose (internal only).

## Sync or async

| Flow | How | Why |
| --- | --- | --- |
| Gateway → services: every page and action of a member | REST, signed caller context | the user waits for the answer |
| Ticket or appointment creation → platform: the organization's **real status** | REST (`/internal/organizations/{id}/standing`) | a suspended organization must be refused **now**, fail closed |
| Public pages → platform: the site's card; booking → queue-service: the queue behind a QR code | REST (`/internal/...`) | the customer waits for the page |
| Gateway → platform: who is calling (`/internal/context`) | REST, every request | authorization |
| Stripe → platform: payment webhook | REST (Stripe calls us), answered after commit | the payment is applied in Tiko's transaction |
| **E-mails** (signup, billing notices, customer e-mails) | **async**: `EmailQueued`, `EmailRequested` | delivery (SMTP) is slow and may fail: retried, never blocks |
| **Purge** of a cancelled organization in queue- and appointment-service | **async**: `OrganizationPurgeRequested` → `OrganizationPurged` | a service that is down purges when it is back (docs/PURGE.md) |
| **Audit** of queue- and appointment-service actions | **async**: `AuditRecorded` | the action does not wait for the audit log |
| **Accounting** (future Odoo connector) | **async**: `InvoiceIssued`, `PaymentRecorded` | a slow ERP never blocks a webhook (docs/ODOO_HOOK.md) |

The old HTTP paths of the async flows are removed (`POST /internal/organizations/{id}/emails`,
`POST /internal/organizations/{id}/purge` in queue- and appointment-service).

## How an event travels

```
service transaction ──▶ event_outbox (same transaction: both commit or neither)
                              │ OutboxRelay, every second, oldest first, FOR UPDATE SKIP LOCKED
                              ▼
            exchange tiko.events (topic, durable), routing key = event type,
            persistent message, publisher confirm (published = the broker has it)
                              │
              ┌───────────────┼──────────────────────┐
              ▼               ▼                      ▼
        queue Q          Q.retry (delay)        Q.dlq (after the last attempt)
              │
   consumer: processed_event + its own writes in ONE transaction, then ACK
```

- **At least once**: the relay may publish an event twice (a crash between publishing and marking
  it), the broker may deliver it twice. Every consumer records the event id in `processed_event` in
  the same transaction as its own writes: the second time, it does nothing.
- **Order**: the relay publishes in insertion order (`event_outbox.seq`); consumers must not rely on
  order across event types (they don't).
- **Retention**: an outbox row is deleted one day after it was published (an e-mail request holds a
  customer's address; it does not stay longer). Unpublished rows stay until they are published.
- **Row-level security** on `event_outbox`: anyone may add an event; only the relay's role
  (`OUTBOX_RELAY`) reads, marks and deletes; the purge deletes an organization's published events.

## Event catalog

Envelope, the same for every event:

```json
{ "id": "uuid", "type": "EmailQueued", "version": 1, "organization_id": "uuid or empty",
  "occurred_at": "2026-11-24T09:00:00Z", "payload": { } }
```

| Type | Version | Producer | Consumer (queue) | Payload | Personal data |
| --- | --- | --- | --- | --- | --- |
| `EmailQueued` | 1 | platform-service | platform-service (`platform.email`): delivers | `emailId` | none (the e-mail stays in `email_outbox`) |
| `EmailRequested` | 2 | queue-service, appointment-service | platform-service (`platform.email-requests`): renders, stores, queues | `recipient`, `template` (customer templates only), `params` | **the recipient and the template's values** — what that e-mail needs, nothing else |
| `OrganizationPurgeRequested` | 1 | platform-service (daily job, 90 days after a cancellation) | queue-service (`queue.purge`), appointment-service (`appointment.purge`) | — | none |
| `OrganizationPurged` | 1 | queue-service, appointment-service | platform-service (`platform.purge`): audit line `SERVICE_DATA_PURGED` | `service`, `deleted` (counts per table) | none |
| `AuditRecorded` | 1 | queue-service, appointment-service | platform-service (`platform.audit`): `audit_log` | `actor` (staff), `code`, `detail` (queue names, codes, periods) | staff only, never a customer |
| `InvoiceIssued` | 1 | platform-service | none yet (accounting connector) | invoice number, kind, plan, period, amount, currency, due date | none |
| `PaymentRecorded` | 1 | platform-service | none yet (accounting connector) | payment id, provider, amount, currency, invoice numbers | none |

A payload that changes meaning gets a new version (EmailRequested went from 1 — written subject and
body — to 2 — template and values; version 1 is no longer accepted).

## Retries and dead letters

| Consumer | Attempts | Delays between attempts | After the last attempt |
| --- | --- | --- | --- |
| `platform.email` (delivery) | `platform.email.max-attempts` = 5 | 30 s, then x3, at most 30 min | the e-mail is **FAILED** (provider console: *E-mails en échec*, with *Renvoyer*) and the event goes to `platform.email.dlq` |
| every other consumer | 5 | 2 s, then x3, at most 5 min | `Q.dlq` |

- A failed attempt is acknowledged and a copy goes to `Q.retry` with the delay as its expiration; the
  broker sends it back to `Q` when it expires. The attempt number travels in the header
  `x-tiko-attempt`, the last error in `x-tiko-error`.
- A message that is not an event at all goes straight to `Q.dlq`.
- An event that can never be applied (unknown organization, malformed, a template a service may not
  ask for) is **logged and dropped**, not retried: retrying would only fill the dead-letter queue.
- A consumer that dies before acknowledging gets the message again (manual acknowledgement), and
  `processed_event` makes it a no-op if its work was already committed.

## When the broker is down

- Signups, payment webhooks, tickets, appointments and every staff action **keep working**: their
  events wait in the outbox (`event_outbox.published_at IS NULL`, with `attempts` and `last_error`).
- The services stay healthy (`management.health.rabbit.enabled=false`).
- When the broker is back, the relay publishes everything that waited, oldest first, and the
  consumers reconnect and redeclare their queues by themselves.

## Inspecting a stuck message

(See "Commands" below for the exact, tested commands.)

1. **Is it still in the sender's outbox?** Unpublished events, oldest first, with the broker's last
   answer.
2. **Is it waiting in a queue?** Messages ready / unacknowledged per queue, and consumers.
3. **Is it in a dead-letter queue?** Read it without removing it: the event, `x-tiko-attempt` and
   `x-tiko-error` tell what failed.
4. **Was it processed?** `processed_event` of the consumer's service.
5. **E-mails**: the provider console lists FAILED e-mails (template, attempts, last error — never the
   recipient or the content) and sends one again.

## Commands

Run from the repository root, with the stack started (`scripts/start.sh`). They print no secret: the
credentials are read inside the containers. In Git Bash on Windows, prefix with `MSYS_NO_PATHCONV=1`.
The database names are those of `.env.example` (`platform`, `tiko` for queue-service, `appointments`).

**1. Events waiting in an outbox** (replace `platform` by `tiko` or `appointments` for the other services):

```sh
docker compose exec postgres sh -c 'psql -U "$POSTGRES_USER" -d platform -c "
  SELECT seq, type, organization_id, created_at, attempts, last_error
  FROM event_outbox WHERE published_at IS NULL ORDER BY seq LIMIT 20"'
```

`attempts` > 0 with a `last_error` such as `NoRouteToHost` or `Connection refused`: the broker is
unreachable; the relay retries every second and nothing needs to be done once the broker is back.

**2. Queues, messages and consumers:**

```sh
docker compose exec rabbitmq rabbitmqctl -q list_queues name messages_ready messages_unacknowledged consumers
```

Each `Q` should have 1 consumer (per service instance); `Q.retry` holds messages waiting for their
next attempt; a non-zero `Q.dlq` needs a look.

**3. Read a dead letter without removing it** (it is put back in the queue):

```sh
docker compose exec rabbitmq sh -c 'rabbitmqadmin --non-interactive -u "$RABBITMQ_DEFAULT_USER" -p "$RABBITMQ_DEFAULT_PASS" \
  get messages -q platform.email.dlq -c 1 -a ack_requeue_true'
```

The headers show `x-tiko-attempt` (attempts made) and `x-tiko-error` (the last error); the payload is
the event envelope. Note: `EmailRequested` holds a customer's address; do not copy it elsewhere.

**4. Was an event processed?**

```sh
docker compose exec postgres sh -c 'psql -U "$POSTGRES_USER" -d platform -c "
  SELECT consumer, processed_at FROM processed_event WHERE event_id = '"'"'<event id>'"'"'"'
```

**5. Replay a dead letter** once its cause is fixed: for an e-mail, use the provider console
(*E-mails en échec* → *Renvoyer*, or `POST /api/platform/admin/emails/{id}/resend`), which queues a
new attempt and writes `EMAIL_RESENT` to the audit log. For another event, publish the envelope again
(same id: a consumer that already processed it ignores it) and remove it from the dead-letter queue:

```sh
docker compose exec -T rabbitmq sh -c 'rabbitmqadmin --non-interactive -u "$RABBITMQ_DEFAULT_USER" -p "$RABBITMQ_DEFAULT_PASS" \
  publish message -e tiko.events -k <event type> -f - -p '"'"'{"content_type":"application/json","delivery_mode":2}'"'"'' < event.json
docker compose exec rabbitmq sh -c 'rabbitmqadmin --non-interactive -u "$RABBITMQ_DEFAULT_USER" -p "$RABBITMQ_DEFAULT_PASS" \
  get messages -q <queue>.dlq -c 1 -a ack_requeue_false'
```

The management UI is not published (port 15672 stays inside the compose network).

## Rate limits of the public pages (not moved)

The public-flow counters (tickets per IP and per queue, reads per IP, bookings per IP) stay **in
memory, per service instance**. Moving them to a shared store is not simple here: RabbitMQ is not a
counter store and there is no Redis; PostgreSQL counters would add a write to every public read. With
one instance per service (today) the limits are exact; with N instances behind a load balancer each
limit is effectively multiplied by N (at most), and a restart resets the counters. The per-device and
per-e-mail caps are **not** affected: they are counted in the database.
