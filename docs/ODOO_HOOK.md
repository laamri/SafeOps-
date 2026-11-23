# Accounting hook (Odoo) — where a connector reads Tiko's events

**Nothing is built.** This page says where a future accounting connector (Odoo or another ERP)
plugs in, what it receives, and the two rules it must keep. Tiko already publishes the events.

## The two rules

1. **Accounting never changes a status.** The flow is one way: Tiko → ERP. The connector reads
   events; Tiko consumes nothing from it. An organization's status (ACTIVE, PAST_DUE, SUSPENDED…)
   changes only through Tiko's own rules (payment webhook, daily job, provider console). If the ERP
   disagrees with Tiko (a payment it cannot match, a missing invoice), a person resolves it in Tiko
   (provider console) — the ERP never writes back.
2. **A slow or absent ERP never blocks a payment webhook.** The webhook commits the payment and
   writes `PaymentRecorded` to platform-service's outbox in the same transaction, then answers
   Stripe. Publishing happens afterwards (the outbox relay); the connector consumes from its own
   durable RabbitMQ queue at its own pace. Nothing in Tiko waits for it.

```
Stripe ──webhook──▶ platform-service ──(same transaction)──▶ event_outbox
                                                                │ relay (async, at least once)
                                                                ▼
                                                  RabbitMQ exchange "tiko.events" (topic)
                                                                │ routing keys InvoiceIssued, PaymentRecorded
                                                                ▼
                                                 queue "accounting.odoo" (declared by the connector)
                                                                │ at the ERP's pace
                                                                ▼
                                                     connector ──▶ Odoo (invoices, payments)
```

## Where to read

- Exchange: **`tiko.events`** (topic, durable). Routing key = event type.
- Bind a durable queue of your own, e.g. `accounting.odoo`, to the routing keys
  **`InvoiceIssued`** and **`PaymentRecorded`**.
- **Declare and bind the queue before relying on it.** RabbitMQ drops an event that no queue is bound
  to: events published while no connector queue exists are not kept for it. The source of truth
  stays in the platform database (`invoice`, `payment`); a first synchronization (backfill) would read
  those — there is no API for it yet.
- Give the connector its own RabbitMQ user, limited to its queue (it needs read on `tiko.events` to
  bind, and configure/write/read on its own queue only):

  ```
  docker compose exec rabbitmq rabbitmqctl add_user odoo '<a generated password>'
  docker compose exec rabbitmq rabbitmqctl set_permissions -p / odoo '^accounting\.odoo.*$' '^accounting\.odoo.*$' '^(accounting\.odoo.*|tiko\.events)$'
  ```

  RabbitMQ is internal to the stack (no published port): a connector runs on the same Docker network,
  or the deployment phase exposes the broker with TLS for it.

## What arrives

Every message is a JSON **envelope** (the same for all Tiko events, see docs/MESSAGING.md):

```json
{
  "id": "0b9e2c1e-…",               // unique per event: the connector's idempotency key
  "type": "InvoiceIssued",
  "version": 1,                      // a changed payload gets a new version, never a new meaning
  "organization_id": "8f14e45f-…",  // the Tiko organization = the ERP customer
  "occurred_at": "2026-12-01T00:00:03Z",
  "payload": { … }
}
```

Headers: `message_id` = the event id, `type` = the event type, persistent, `application/json`.

### `InvoiceIssued` (version 1)

| field | | example |
| --- | --- | --- |
| `invoiceId` | Tiko's invoice id | `"3c9d…"` |
| `number` | invoice number, unique | `"TK-2026-000042"` |
| `kind` | `FIRST_MONTH`, `MONTHLY` or `UPGRADE` (pro rata) | `"MONTHLY"` |
| `plan` | `ESSENTIEL`, `PRO`, `MULTI_SITES` | `"PRO"` |
| `periodStart`, `periodEnd` | the period billed (dates, Africa/Casablanca) | `"2026-12-01"`, `"2026-12-31"` |
| `amountMinor` | centimes; **null while the plan price is not decided** | `49900` / `null` |
| `currency` | ISO 4217 | `"MAD"` |
| `dueDate` | | `"2026-12-01"` |

### `PaymentRecorded` (version 1)

| field | | example |
| --- | --- | --- |
| `paymentId` | Tiko's payment id | `"a1b2…"` |
| `provider` | `STRIPE` or `FAKE` (a connector should ignore `FAKE`) | `"STRIPE"` |
| `amountMinor`, `currency` | what was paid | `49900`, `"MAD"` |
| `invoices` | the invoice numbers this payment paid | `["TK-2026-000042"]` |
| `recordedAt` | when Tiko applied it | `"2026-12-01T09:12:44+01:00"` |

**No personal data**: no e-mail, no name, no card data — ids, numbers and amounts only. The ERP links
an `organization_id` to its customer record once (name and billing address entered in the ERP, or
read later from an API that does not exist yet).

## What the connector must do

- **Idempotency**: delivery is at least once. Store each processed event `id`; a second delivery
  does nothing. In Odoo, the invoice `number` / Tiko `paymentId` as external reference is a natural
  unique key.
- **Order**: a `PaymentRecorded` may arrive before the matching `InvoiceIssued` was processed (retries,
  restarts). Park the payment and retry it, or create the invoice from Tiko's data when it arrives.
- **Failures**: acknowledge only after Odoo accepted the write. Retry with a delay; after a limit, park
  the event in a dead-letter queue of your own (the pattern Tiko's consumers use: `Q.retry` with a
  per-message delay, `Q.dlq` after the last attempt — see docs/MESSAGING.md).
- **Never** call back into Tiko to change anything.

## Known gaps (for when the connector is built)

- Invoices voided after a downgrade (`status = VOID`) publish no event yet (an `InvoiceVoided` would be
  needed for the ERP to cancel them).
- No backfill API: a connector starting late misses earlier events (they are in the platform tables).
- Amounts are `null` while the plan prices are not decided: the connector must not post them.
