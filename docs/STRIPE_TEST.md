# Stripe TEST mode, end to end

Tiko takes payments through Stripe **in test mode only**: the platform refuses to start with a key
that is not `sk_test_...`. Nothing here charges a real card. Card numbers are typed on Stripe's own
page; Tiko never sees them and stores only the Checkout Session reference (`payment.provider_ref`).

Without Stripe keys the stack uses the **fake provider** (same signed-event flow, simulated payment
page). Everything below needs your own Stripe test account.

## 1. Keys, in `.env` only

`.env` is git-ignored; never put a key anywhere else. From the Stripe dashboard, in **test mode**:

```
STRIPE_SECRET_KEY=sk_test_...          # Developers > API keys > Secret key (test)
STRIPE_WEBHOOK_SECRET=whsec_...        # printed by "stripe listen" (step 3)
PLATFORM_PAYMENTS_PROVIDER=stripe      # or "auto": Stripe as soon as both keys are set
# the plan prices are not decided yet: provisional TEST prices in centimes, only to try Stripe
PLATFORM_PROVISIONAL_PRICES=ESSENTIEL:19900,PRO:49900,MULTI_SITES:99900
```

## 2. Start the stack

```
scripts/start.sh            # or .\scripts\start.ps1 on Windows
```

The platform logs which provider it uses (the name only, never a key):

```
docker compose logs platform-service | grep "payment provider"
# payment provider: STRIPE
```

## 3. Forward Stripe's webhooks with the Stripe CLI

Stripe cannot reach `localhost`; the CLI forwards the events to the gateway's public webhook route.

With the CLI installed (https://docs.stripe.com/stripe-cli):

```
stripe login
stripe listen --events checkout.session.completed \
  --forward-to http://localhost:8888/api/platform/webhooks/stripe
```

Or without installing it (the key is read from your environment, never typed in the command):

```
docker run --rm -it -e STRIPE_API_KEY="$STRIPE_SECRET_KEY" stripe/stripe-cli \
  listen --events checkout.session.completed \
  --forward-to http://host.docker.internal:8888/api/platform/webhooks/stripe
```

(`8888` is `GATEWAY_PORT` from `.env`.) The CLI prints `Ready! Your webhook signing secret is whsec_...`:
put it in `.env` as `STRIPE_WEBHOOK_SECRET`, then reload the platform so it reads it:

```
docker compose up -d platform-service
```

## 4. Pay

1. Open the web app (`http://localhost:3000/signup`), create an organization, confirm the e-mail
   (the signup page shows the e-mail in fake e-mail mode), then **Continuer vers le paiement**.
2. On Stripe's page, test card `4242 4242 4242 4242`, any future date, any CVC.
3. The CLI shows `checkout.session.completed` forwarded and `[200]`. The organization becomes
   **ACTIVE** only when that signed event arrives, never because the browser came back.

Check what was recorded (no card data, no payer e-mail: only ids, types and outcomes):

```
docker compose exec postgres psql -U "$POSTGRES_SUPERUSER" -d platform -c \
  "SELECT event_id, type, outcome, received_at FROM webhook_event ORDER BY received_at DESC LIMIT 5"
docker compose exec postgres psql -U "$POSTGRES_SUPERUSER" -d platform -c \
  "SELECT provider, provider_ref, amount_minor, currency, status FROM payment ORDER BY created_at DESC LIMIT 5"
docker compose logs platform-service | grep "provider event"
```

## 5. Duplicate and out-of-order events

**Duplicate** (Stripe retries a delivery): resend the same event.

```
stripe events resend evt_...      # the id printed by "stripe listen"
```

The platform answers `{"outcome":"DUPLICATE"}`: the event is recorded once, the payment applied once,
one `PaymentRecorded` event for accounting.

**Out of order** (Stripe does not guarantee the order): an event older than the newest one already
applied for the organization is ignored as `IGNORED_STALE` and listed in the provider console under
**Paiements à vérifier** (a human checks it). The CLI cannot produce an older event on demand: this
case is covered by the automated tests below, with Stripe-shaped, Stripe-signed events.

**Forged or replayed**: a wrong signature, or a signature older than 5 minutes, is refused with 400
before the body is read.

## 6. The same checks without Stripe (automated)

```
cd backend/platform-service
mvn -B verify -Dtest='StripeWebhookTest,WebhookTest,PaymentProviderTest'
```

- `StripeWebhookTest`: Stripe-shaped `checkout.session.completed` (with the payer details Stripe
  includes) through `POST /api/platform/webhooks/stripe`, signed with Stripe's scheme: applied once,
  `DUPLICATE`, `IGNORED_STALE`, forged refused; every table scanned: no payer e-mail, name or
  payment intent stored.
- `WebhookTest`: the same rules with the fake provider, plus a webhook while the message broker is
  down (the payment is applied; its events wait in the outbox).
- `PaymentProviderTest`: test-mode keys only, the Checkout Session request, Stripe's errors hidden.

## What is kept, what is not

| Kept (platform database) | Never kept |
| --- | --- |
| Checkout Session id (`payment.provider_ref`), amount, currency, status | card number, expiry, CVC (typed on Stripe's page only) |
| Stripe event id, type, creation time, outcome (`webhook_event`) | the event body (payer e-mail, name, address, payment intent) |
| invoice paid, audit line `PAYMENT_RECEIVED`, `PaymentRecorded` event (ids, amounts) | any secret key in logs (the provider's name only is logged) |
