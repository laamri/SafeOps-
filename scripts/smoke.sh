#!/usr/bin/env bash
# Smoke test of the RUNNING stack (after scripts/start.sh or start.ps1). Needs bash, curl, docker.
#
#   1. a fresh start is empty: no organization, membership, site, queue, ticket, appointment,
#      and no user in the Keycloak realm            (skip with --not-fresh on a stack in use)
#   2. forged X-Auth-* headers are refused: through the gateway, and straight at each service
#      from inside the backend network (the gateway is bypassed)
#   3. a signup through the gateway: organization PENDING_PAYMENT, simulated e-mail, verification
#      link, simulated payment -> ACTIVE; exactly one account appears in Keycloak
#   4. re-running the Keycloak bootstrap changes nothing
#   5. plans, modules, roles, support access: the limits and modules are in the plan table, the
#      last-ORG_ADMIN trigger and the support grants' row-level security exist, and every new
#      endpoint (audit, exports, statistics, transfer, support access) refuses a caller without a token
#   6. customers without an account: unknown codes and links find nothing, a ticket id is not a
#      token, the internal code lookup is for signed services only, reads are rate limited
#   7. the message broker is healthy and not published on the host; every service has its outbox
#
# On Windows (Git Bash), run with MSYS_NO_PATHCONV=1 so container paths are not rewritten.
#
# Exit code 0 only if every check passed. Prints no secret.
set -uo pipefail
cd "$(dirname "$0")/.."

FRESH=1
[ "${1:-}" = "--not-fresh" ] && FRESH=0

value() { local v="${!1:-}"; [ -n "$v" ] || v="$(grep -E "^$1=" .env | head -n1 | cut -d= -f2-)"; echo "${v:-$2}"; }
GATEWAY="http://localhost:$(value GATEWAY_PORT 8888)"
DC="docker compose"
passed=0; failed=0
check() { # check <description> <expected> <actual>
  if [ "$2" = "$3" ]; then echo "  PASS  $1"; passed=$((passed + 1)); else echo "  FAIL  $1 (expected $2, got $3)"; failed=$((failed + 1)); fi
}
kc_users() {
  $DC exec -T keycloak bash -c '/opt/keycloak/bin/kcadm.sh config credentials --config /tmp/kcadm.config --server http://localhost:8080 --realm master --user "$KC_BOOTSTRAP_ADMIN_USERNAME" --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" >/dev/null 2>&1 && /opt/keycloak/bin/kcadm.sh get users -r tiko --config /tmp/kcadm.config --fields id 2>/dev/null' \
    | grep -c '"id"'
}
http_code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
# the counts are read as superuser: row-level security does not hide anything from it
super() { $DC exec -T postgres psql -qtA -U "$(value POSTGRES_SUPERUSER postgres)" -d "$1" -c "$2" 2>/dev/null | tr -d '[:space:]'; }

echo "Tiko smoke test against $GATEWAY"

# ---------------------------------------------------------------- 1. fresh start
if [ "$FRESH" = 1 ]; then
  echo "1. a fresh start is empty"
  platform_db="$(value PLATFORM_DB_NAME platform)"; queue_db="$(value QUEUE_DB_NAME tiko)"; appointments_db="$(value APPOINTMENTS_DB_NAME appointments)"
  check "no organization"   0 "$(super "$platform_db" 'SELECT count(*) FROM organization')"
  check "no membership"     0 "$(super "$platform_db" 'SELECT count(*) FROM membership')"
  check "no site"           0 "$(super "$platform_db" 'SELECT count(*) FROM site')"
  check "no queue"          0 "$(super "$queue_db" 'SELECT count(*) FROM service_queue')"
  check "no ticket"         0 "$(super "$queue_db" 'SELECT count(*) FROM ticket')"
  check "no appointment"    0 "$(super "$appointments_db" 'SELECT count(*) FROM appointment')"
  check "no Keycloak user in realm tiko" 0 "$(kc_users)"
else
  echo "1. (skipped: --not-fresh)"
fi

# ---------------------------------------------------------------- 2. forged headers
echo "2. forged X-Auth-* headers are refused"
FORGED=(-H 'X-Auth-Subject: attacker' -H 'X-Auth-Org-Id: 00000000-0000-0000-0000-000000000001' -H 'X-Auth-Role: ORG_ADMIN'
        -H 'X-Auth-Site-Ids: s1' -H 'X-Auth-Org-Status: ACTIVE' -H 'X-Auth-Timestamp: 1' -H 'X-Auth-Signature: forged')
for path in /api/platform/me /api/platform/staff "/api/queues?siteId=s1" "/api/appointments?siteId=s1"; do
  check "gateway, no token, forged headers: $path" 401 "$(http_code "${FORGED[@]}" "$GATEWAY$path")"
done
check "public queue page through the gateway, unknown code" 404 "$(http_code "$GATEWAY/api/public/queues/no-such-code")"
check "public ticket creation, unknown code, forged headers ignored" 404 "$(http_code -X POST "${FORGED[@]}" -H 'Content-Type: application/json' -d '{}' "$GATEWAY/api/public/queues/no-such-code/tickets")"
check "gateway, invalid bearer token" 401 "$(http_code -H 'Authorization: Bearer not-a-token' "${FORGED[@]}" "$GATEWAY/api/platform/me")"
# straight at the services, from inside the backend network: the gateway is not in the way
for target in "platform-service:8085/api/platform/me" "queue-service:8081/api/queues?siteId=s1" "appointment-service:8082/api/appointments?siteId=s1"; do
  status="$($DC exec -T api-gateway sh -c "wget -S -q -O /dev/null --header 'X-Auth-Subject: attacker' --header 'X-Auth-Org-Id: o' --header 'X-Auth-Role: ORG_ADMIN' --header 'X-Auth-Site-Ids: s1' --header 'X-Auth-Signature: forged' --header 'X-Auth-Timestamp: 1' 'http://$target' 2>&1" | grep -oE 'HTTP/[0-9.]+ [0-9]+' | tail -n1 | awk '{print $2}')"
  check "direct to ${target%%/*}, forged headers" 401 "${status:-none}"
done
for service in platform-service:8085 queue-service:8081 appointment-service:8082; do
  # "docker compose port" prints nothing, or ":0", when the port is not published
  published="$($DC port "${service%%:*}" "${service##*:}" 2>/dev/null | grep -v '^:0$' || true)"
  check "${service%%:*} is not published on the host" "none" "${published:-none}"
done

# ---------------------------------------------------------------- 3. signup through the gateway
echo "3. signup through the gateway"
email="smoke-$(date +%s)@example.test"
created="$(curl -s -X POST "$GATEWAY/api/platform/signup" -H 'Content-Type: application/json' \
  -d "{\"organizationName\":\"Smoke test\",\"type\":\"clinic\",\"plan\":\"PRO\",\"adminName\":\"Smoke Admin\",\"email\":\"$email\",\"password\":\"Smoke-test-$(date +%s)-pass\"}")"
json() { echo "$1" | sed -n "s/.*\"$2\":\"\([^\"]*\)\".*/\1/p"; }
signup_id="$(json "$created" signupId)"; signup_token="$(json "$created" signupToken)"
check "signup answers PENDING_PAYMENT" PENDING_PAYMENT "$(json "$created" status)"
emails="$(curl -s "$GATEWAY/api/platform/signup/$signup_id/emails" -H "X-Signup-Token: $signup_token")"
verification="$(echo "$emails" | grep -oE 'token=[A-Za-z0-9_-]+' | head -n1 | cut -d= -f2)"
check "the (simulated) e-mail holds a verification link" yes "$([ -n "$verification" ] && echo yes || echo no)"
check "the signup cannot pay before the e-mail is verified" 409 "$(http_code -X POST "$GATEWAY/api/platform/signup/$signup_id/checkout" -H "X-Signup-Token: $signup_token")"
check "the verification link works once" 200 "$(http_code -X POST "$GATEWAY/api/platform/signup/verify" -H 'Content-Type: application/json' -d "{\"token\":\"$verification\"}")"
check "and not twice" 400 "$(http_code -X POST "$GATEWAY/api/platform/signup/verify" -H 'Content-Type: application/json' -d "{\"token\":\"$verification\"}")"
check "another signup token opens nothing" 404 "$(http_code "$GATEWAY/api/platform/signup/$signup_id" -H 'X-Signup-Token: wrong')"
checkout="$(curl -s -X POST "$GATEWAY/api/platform/signup/$signup_id/checkout" -H "X-Signup-Token: $signup_token")"
session="$(echo "$checkout" | grep -oE 'session=fake_cs_[A-Za-z0-9_-]+' | cut -d= -f2)"
if [ -n "$session" ]; then
  check "the provider's webhook refuses an unsigned event" 400 "$(http_code -X POST "$GATEWAY/api/platform/webhooks/fake" -H 'Content-Type: application/json' -d '{"id":"evt_forged","type":"checkout.session.completed","created":1}')"
  check "the fake provider's page confirms the payment" APPLIED "$(json "$(curl -s -X POST "$GATEWAY/api/platform/payments/fake/complete" -H 'Content-Type: application/json' -d "{\"session\":\"$session\"}")" outcome)"
  status_now="$(json "$(curl -s "$GATEWAY/api/platform/signup/$signup_id" -H "X-Signup-Token: $signup_token")" status)"
  check "the signed payment event activates the organization" ACTIVE "$status_now"
else
  echo "  SKIP  payment: the stack runs Stripe TEST mode (pay on Stripe's page, see README)"
fi
if [ "$FRESH" = 1 ]; then
  check "exactly one organization now" 1 "$(super "$(value PLATFORM_DB_NAME platform)" 'SELECT count(*) FROM organization')"
  check "exactly one Keycloak account now" 1 "$(kc_users)"
fi

# ---------------------------------------------------------------- 4. Keycloak bootstrap twice
echo "4. re-running the Keycloak bootstrap twice changes nothing and breaks nothing"
secret_hash() { $DC exec -T platform-service sh -c 'sha256sum /bootstrap/platform.properties 2>/dev/null | cut -c1-64'; }
before_hash="$(secret_hash)"
for run in 1 2; do
  $DC run --rm --no-deps keycloak-init >/dev/null 2>&1
  check "keycloak-init run $run succeeds" 0 "$?"
done
check "the platform's client secret is unchanged (compared by hash, never printed)" "$before_hash" "$(secret_hash)"
# platform-service still talks to Keycloak's admin API: a new signup creates its account
again="$(curl -s -X POST "$GATEWAY/api/platform/signup" -H 'Content-Type: application/json'   -d "{\"organizationName\":\"Smoke twice\",\"type\":\"agency\",\"plan\":\"ESSENTIEL\",\"adminName\":\"Smoke Two\",\"email\":\"twice-$(date +%s)@example.test\",\"password\":\"Smoke-test-$(date +%s)-pass\"}")"
check "platform-service still creates Keycloak accounts after the reruns" PENDING_PAYMENT "$(json "$again" status)"

# ---------------------------------------------------------------- 5. plans, modules, roles, support access (2C)
echo "5. plans, modules, roles and support access"
PDB="$(value PLATFORM_DB_NAME platform)"
check "limits live in the plan table: Essentiel 1 site / 3 staff" "1|3" "$(super "$PDB" "SELECT max_sites || '|' || max_staff FROM plan WHERE code = 'ESSENTIEL'")"
check "Pro 3 sites / 10 staff" "3|10" "$(super "$PDB" "SELECT max_sites || '|' || max_staff FROM plan WHERE code = 'PRO'")"
check "Multi-sites unlimited" "t" "$(super "$PDB" "SELECT max_sites IS NULL AND max_staff IS NULL FROM plan WHERE code = 'MULTI_SITES'")"
check "Essentiel has no optional module" "0" "$(super "$PDB" "SELECT cardinality(modules) FROM plan WHERE code = 'ESSENTIEL'")"
check "FULL_STATS on Pro and Multi-sites, AUDIT on Multi-sites only" "MULTI_SITES,PRO|MULTI_SITES" \
  "$(super "$PDB" "SELECT string_agg(code, ',' ORDER BY code) FILTER (WHERE 'FULL_STATS' = ANY (modules)) || '|' || string_agg(code, ',' ORDER BY code) FILTER (WHERE 'AUDIT' = ANY (modules)) FROM plan")"
check "the database keeps one active ORG_ADMIN per organization (trigger)" 1 "$(super "$PDB" "SELECT count(*) FROM pg_trigger WHERE tgname = 'membership_keeps_an_admin'")"
check "support grants are guarded by forced row-level security" "t" "$(super "$PDB" "SELECT relrowsecurity AND relforcerowsecurity FROM pg_class WHERE relname = 'support_grant'")"
check "no support grant exists by default" 0 "$(super "$PDB" 'SELECT count(*) FROM support_grant')"
for path in /api/platform/audit /api/platform/admin/audit /api/platform/admin/payments-to-review /api/platform/support-access \
            /api/platform/export/full "/api/stats?siteId=s1" "/api/stats/full?siteId=s1&from=2026-01-01&to=2026-01-02" /api/export/full \
            "/api/tickets/export?siteId=s1&from=2026-01-01&to=2026-01-02" "/api/appointments/export?siteId=s1" /api/appointments/export/full; do
  check "no token, forged headers: $path" 401 "$(http_code "${FORGED[@]}" "$GATEWAY$path")"
done
check "ticket transfer, no token" 401 "$(http_code -X POST "${FORGED[@]}" -H 'Content-Type: application/json' -d '{"toQueueId":1}' "$GATEWAY/api/tickets/00000000-0000-0000-0000-000000000001/transfer")"
# the provider's context is resolved by the platform only for the gateway (a signed service call)
status="$($DC exec -T api-gateway sh -c "wget -S -q -O /dev/null 'http://platform-service:8085/internal/context?subject=x&organization=00000000-0000-0000-0000-000000000001' 2>&1" | grep -oE 'HTTP/[0-9.]+ [0-9]+' | tail -n1 | awk '{print $2}')"
check "the internal context (support access) refuses an unsigned caller" 401 "${status:-none}"

# ---------------------------------------------------------------- 6. the customer side (2D)
echo "6. customers without an account: codes, tokens, limits"
TOKEN43="AbCdEfGhIjKlMnOpQrStUvWxYz0123456789-_abcde"
check "an unknown QR code finds nothing (no token needed)" 404 "$(http_code "$GATEWAY/api/public/queues/no-such-code")"
check "an unknown ticket token finds nothing" 404 "$(http_code "$GATEWAY/api/public/tickets/$TOKEN43")"
check "a ticket id is not a tracking token" 404 "$(http_code "$GATEWAY/api/public/tickets/00000000-0000-0000-0000-000000000001")"
check "booking on an unknown QR code finds nothing" 404 "$(http_code "$GATEWAY/api/public/booking/no-such-code/slots")"
check "an unknown management link finds nothing" 404 "$(http_code "$GATEWAY/api/public/appointments/$TOKEN43")"
check "queue-service resolves a public code for appointment-service only (signed)" 401 \
  "$($DC exec -T api-gateway sh -c "wget -S -q -O /dev/null 'http://queue-service:8081/internal/public-queues/x' 2>&1" | grep -oE 'HTTP/[0-9.]+ [0-9]+' | tail -n1 | awk '{print $2}')"
QDB="$(value QUEUE_DB_NAME queue)"
check "tickets store only the hash of their tracking token" "varchar" "$(super "$QDB" "SELECT CASE WHEN count(*) = 2 THEN 'varchar' END FROM information_schema.columns WHERE table_name = 'ticket' AND column_name IN ('tracking_hash', 'device_hash') AND data_type = 'character varying'")"
# sent 16 at a time: the window is one minute, and a slow machine must not spread them over two
limited="$(seq 1 160 | xargs -P 16 -I{} curl -s -o /dev/null -w '%{http_code}\n' "$GATEWAY/api/public/queues/no-such-code" | grep -c '^429$')"
check "reads from one client are rate limited (120 a minute)" yes "$([ "$limited" -ge 1 ] && echo yes || echo no)"

# ---------------------------------------------------------------- 7. the message broker (phase 3)
echo "7. message broker and outboxes"
check "RabbitMQ is healthy" healthy "$(docker inspect -f '{{.State.Health.Status}}' "$($DC ps -q rabbitmq)" 2>/dev/null)"
for port in 5672 15672; do
  published="$($DC port rabbitmq "$port" 2>/dev/null | grep -v '^:0$' || true)"
  check "RabbitMQ port $port is not published on the host" "none" "${published:-none}"
done
for db in "$(value PLATFORM_DB_NAME platform)" "$(value QUEUE_DB_NAME queue)" "$(value APPOINTMENTS_DB_NAME appointments)"; do
  check "$db has an event outbox and an idempotency table" 2 "$(super "$db" "SELECT count(*) FROM pg_tables WHERE tablename IN ('event_outbox', 'processed_event')")"
  check "$db: its event outbox is guarded by forced row-level security" t "$(super "$db" "SELECT relrowsecurity AND relforcerowsecurity FROM pg_class WHERE relname = 'event_outbox'")"
done

echo
echo "$passed passed, $failed failed"
[ "$failed" = 0 ]
