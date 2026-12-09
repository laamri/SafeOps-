#!/usr/bin/env bash
# Brings Keycloak to the state the Tiko stack expects, from nothing, every time.
#
#   realm "tiko"           citizen self-registration; staff membership is managed by the organization
#                          (signup, staff invitations). No realm role, no group, no test user:
#                          organizations, roles and sites live in the platform database.
#   client "frontend"      public, Authorization Code + PKCE (S256) only - used by keycloak-js
#   client "tiko-backend"  confidential, service account - the api-gateway's own client
#   client "tiko-platform" confidential, service account - platform-service's admin API client;
#                          its service account gets view-users + manage-users, nothing else
#   audience "tiko-api"    added to the frontend and gateway tokens; the gateway requires it
#
# Then it reads each client's generated secret back from Keycloak and writes it to the named
# volume of the service that owns it: gateway.properties on gateway-secrets (gateway uid) and
# platform.properties on platform-secrets (platform uid). Each file is readable by its service only.
# No secret lives in git, in an image or in docker-compose.yml.
#
# Idempotent: each object is created when missing, then updated to the desired state.
set -euo pipefail

KC_URL="${KC_URL:-http://keycloak:8080}"
REALM="${REALM:-tiko}"
OUT_DIR="${OUT_DIR:-/bootstrap}"
# comma separated origins the frontend is served from
FRONTEND_ORIGINS="${FRONTEND_ORIGINS:-http://localhost:3000,http://localhost:5173}"
# each origin's home page and /auth/return (sign out, then sign in with another account)
POST_LOGOUT_REDIRECT_URIS=""
for origin in ${FRONTEND_ORIGINS//,/ }; do POST_LOGOUT_REDIRECT_URIS+="${POST_LOGOUT_REDIRECT_URIS:+##}$origin/##$origin/auth/return"; done
API_AUDIENCE="${API_AUDIENCE:-tiko-api}"
BACKEND_CLIENT_ID="${BACKEND_CLIENT_ID:-tiko-backend}"
BACKEND_CLIENT_SECRET="${BACKEND_CLIENT_SECRET:-}"
# uid each service runs as (backend/*/Dockerfile): the only reader of its own secret file
SECRET_OWNER_UID="${SECRET_OWNER_UID:-10001}"
# platform-service: creates and manages user accounts (signup, staff); its own client and volume
PLATFORM_CLIENT_ID="${PLATFORM_CLIENT_ID:-tiko-platform}"
PLATFORM_OUT_DIR="${PLATFORM_OUT_DIR:-/platform-bootstrap}"
PLATFORM_OWNER_UID="${PLATFORM_OWNER_UID:-10002}"

KCADM=/opt/keycloak/bin/kcadm.sh
KC_CONFIG=/tmp/kcadm.config
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

kc() { "$KCADM" "$@" --config "$KC_CONFIG"; }
log() { echo "[keycloak-init] $*"; }
# kcadm keeps an admin token that can expire during a slow run; re-login at phase boundaries.
login() {
  "$KCADM" config credentials --config "$KC_CONFIG" --server "$KC_URL" --realm master \
    --user "$KC_ADMIN" --password "$KC_ADMIN_PASSWORD" >/dev/null 2>&1 \
    || { log "Keycloak login failed"; exit 1; }
}

# ------------------------------------------------------------------ login (waits for Keycloak)
for attempt in $(seq 1 60); do
  if "$KCADM" config credentials --config "$KC_CONFIG" --server "$KC_URL" --realm master \
       --user "$KC_ADMIN" --password "$KC_ADMIN_PASSWORD" >"$TMP/admin-login.log" 2>&1; then
    break
  fi
  if grep -Eiq 'invalid_grant|invalid user credentials|account is not fully set up' "$TMP/admin-login.log"; then
    log "Keycloak rejected the admin login. Check the existing master account and KC_ADMIN / KC_ADMIN_PASSWORD in .env."
    exit 1
  fi
  [ "$attempt" = 60 ] && { log "Could not authenticate to Keycloak at $KC_URL after $attempt attempts"; exit 1; }
  log "waiting for Keycloak ($attempt)..."
  sleep 3
done
log "logged in to $KC_URL"

# ------------------------------------------------------------------ helpers
client_uuid() {
  kc get clients -r "$REALM" -q "clientId=$1" --fields id --format csv --noquotes | head -n1 | tr -d '\r'
}

# "a,b" -> ["a/*","b/*"]   (suffix appended to each entry)
json_list() {
  local IFS=',' out="" item
  for item in $1; do out="$out\"$item$2\","; done
  echo "[${out%,}]"
}

# create-or-update a client from a JSON representation
ensure_client() {
  local client_id="$1" file="$2" id
  id=$(client_uuid "$client_id")
  if [ -z "$id" ]; then
    kc create clients -r "$REALM" -f "$file" >/dev/null
    log "client $client_id created"
  else
    kc update "clients/$id" -r "$REALM" -f "$file"
    log "client $client_id updated"
  fi
}

ensure_audience_mapper() {
  local client_id="$1" id
  id=$(client_uuid "$client_id")
  if kc get "clients/$id/protocol-mappers/models" -r "$REALM" --fields name --format csv --noquotes \
       | tr -d '\r' | grep -qx "audience-$API_AUDIENCE"; then
    return
  fi
  kc create "clients/$id/protocol-mappers/models" -r "$REALM" \
    -s "name=audience-$API_AUDIENCE" -s protocol=openid-connect -s protocolMapper=oidc-audience-mapper \
    -s "config.\"included.custom.audience\"=$API_AUDIENCE" \
    -s 'config."access.token.claim"=true' -s 'config."id.token.claim"=false' >/dev/null
  log "audience mapper added to $client_id"
}

# ------------------------------------------------------------------ realm
if ! kc get "realms/$REALM" >/dev/null 2>&1; then
  kc create realms -s "realm=$REALM" -s enabled=true >/dev/null
  log "realm $REALM created"
fi
kc update "realms/$REALM" \
  -s displayName=Connexion -s 'displayNameHtml=Connexion' -s registrationAllowed=true -s loginWithEmailAllowed=true \
  -s verifyEmail=true -s resetPasswordAllowed=true -s bruteForceProtected=true \
  -s accessTokenLifespan=300 -s ssoSessionIdleTimeout=1800 -s sslRequired=external
if [[ -n "${TIKO_SMTP_HOST:-}" && -n "${TIKO_MAIL_FROM:-}" ]]; then
  kc update "realms/$REALM" \
    -s "smtpServer.host=$TIKO_SMTP_HOST" -s "smtpServer.port=${TIKO_SMTP_PORT:-587}" \
    -s "smtpServer.from=$TIKO_MAIL_FROM" -s "smtpServer.auth=${TIKO_SMTP_AUTH:-true}" \
    -s "smtpServer.starttls=${TIKO_SMTP_STARTTLS:-true}" -s "smtpServer.user=${TIKO_SMTP_USER:-}" \
    -s "smtpServer.password=${TIKO_SMTP_PASSWORD:-}" >/dev/null
fi
log "realm $REALM updated"

log "realm $REALM: citizen self-registration on, no realm roles"

# ------------------------------------------------------------------ clients
cat > "$TMP/frontend.json" <<EOF
{
  "clientId": "frontend",
  "name": "Tiko web",
  "enabled": true,
  "protocol": "openid-connect",
  "publicClient": true,
  "standardFlowEnabled": true,
  "implicitFlowEnabled": false,
  "directAccessGrantsEnabled": false,
  "serviceAccountsEnabled": false,
  "frontchannelLogout": true,
  "rootUrl": "${FRONTEND_ORIGINS%%,*}",
  "baseUrl": "/auth/return",
  "redirectUris": $(json_list "$FRONTEND_ORIGINS" "/auth/return"),
  "webOrigins": $(json_list "$FRONTEND_ORIGINS" ""),
  "attributes": {
    "pkce.code.challenge.method": "S256",
    "post.logout.redirect.uris": "$POST_LOGOUT_REDIRECT_URIS"
  }
}
EOF
ensure_client frontend "$TMP/frontend.json"
log "frontend client ensured"

cat > "$TMP/backend.json" <<EOF
{
  "clientId": "$BACKEND_CLIENT_ID",
  "name": "Tiko api-gateway",
  "enabled": true,
  "protocol": "openid-connect",
  "publicClient": false,
  "clientAuthenticatorType": "client-secret",
  "standardFlowEnabled": false,
  "implicitFlowEnabled": false,
  "directAccessGrantsEnabled": false,
  "serviceAccountsEnabled": true
}
EOF
ensure_client "$BACKEND_CLIENT_ID" "$TMP/backend.json"
log "backend client ensured"
if [ -n "$BACKEND_CLIENT_SECRET" ]; then
  BACKEND_UUID=$(client_uuid "$BACKEND_CLIENT_ID")
  kc update "clients/$BACKEND_UUID" -r "$REALM" -s "secret=$BACKEND_CLIENT_SECRET"
  log "configured the supplied secret for $BACKEND_CLIENT_ID"
fi

cat > "$TMP/platform.json" <<EOF
{
  "clientId": "$PLATFORM_CLIENT_ID",
  "name": "Tiko platform (accounts)",
  "enabled": true,
  "protocol": "openid-connect",
  "publicClient": false,
  "clientAuthenticatorType": "client-secret",
  "standardFlowEnabled": false,
  "implicitFlowEnabled": false,
  "directAccessGrantsEnabled": false,
  "serviceAccountsEnabled": true
}
EOF
ensure_client "$PLATFORM_CLIENT_ID" "$TMP/platform.json"
# accounts (create, update, verify, enable/disable users), plus the mirror of PostgreSQL:
#   - domains: the frontend client's redirect URIs and web origins follow the organizations' addresses
#   - roles: groups tenants/<handle>/{ORG_ADMIN,MANAGER,AGENT,CITIZEN} (read-only copy of the memberships)
# No realm admin and no realm role.
for role in view-users manage-users query-groups view-clients manage-clients; do
  kc add-roles -r "$REALM" --uusername "service-account-$PLATFORM_CLIENT_ID" --cclientid realm-management --rolename "$role"
done
log "platform client ensured: users, groups mirror, frontend client origins"

ensure_audience_mapper frontend
ensure_audience_mapper "$BACKEND_CLIENT_ID"
log "audience mappers ensured"

# ------------------------------------------------------------------ secret hand-off
login
BACKEND_UUID=$(client_uuid "$BACKEND_CLIENT_ID")
SECRET=$(kc get "clients/$BACKEND_UUID/client-secret" -r "$REALM" \
  | sed -n 's/.*"value"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')
[ -n "$SECRET" ] || { log "could not read the $BACKEND_CLIENT_ID secret"; exit 1; }
# a generated secret is letters, digits, "-" or "_": anything else means it was not read correctly
[[ "$SECRET" =~ ^[A-Za-z0-9_-]{16,}$ ]] || { log "the $BACKEND_CLIENT_ID secret read back has an unexpected shape"; exit 1; }
[ -z "$BACKEND_CLIENT_SECRET" ] || [ "$SECRET" = "$BACKEND_CLIENT_SECRET" ] \
  || { log "the configured $BACKEND_CLIENT_ID secret did not match"; exit 1; }

mkdir -p "$OUT_DIR"
umask 077
# earlier runs wrote other secrets to gateway-secrets; never leave a stale copy behind
rm -f "$OUT_DIR/staff-admin.properties"
cat > "$OUT_DIR/gateway.properties.tmp" <<EOF
# written by keycloak/bootstrap.sh - do not edit, re-run keycloak-init instead
provider.client-id=$BACKEND_CLIENT_ID
provider.client-secret=$SECRET
EOF
mv "$OUT_DIR/gateway.properties.tmp" "$OUT_DIR/gateway.properties"
# readable by the gateway's uid only
chown "$SECRET_OWNER_UID:$SECRET_OWNER_UID" "$OUT_DIR/gateway.properties" 2>/dev/null || true
chmod 400 "$OUT_DIR/gateway.properties"
log "secret of $BACKEND_CLIENT_ID written to $OUT_DIR/gateway.properties"

PLATFORM_UUID=$(client_uuid "$PLATFORM_CLIENT_ID")
PLATFORM_SECRET=$(kc get "clients/$PLATFORM_UUID/client-secret" -r "$REALM"   | sed -n 's/.*"value"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')
[ -n "$PLATFORM_SECRET" ] || { log "could not read the $PLATFORM_CLIENT_ID secret"; exit 1; }
# a generated secret is letters, digits, "-" or "_": anything else means it was not read correctly
[[ "$PLATFORM_SECRET" =~ ^[A-Za-z0-9_-]{16,}$ ]] || { log "the $PLATFORM_CLIENT_ID secret read back has an unexpected shape"; exit 1; }
mkdir -p "$PLATFORM_OUT_DIR"
cat > "$PLATFORM_OUT_DIR/platform.properties.tmp" <<EOF
# written by keycloak/bootstrap.sh - do not edit, re-run keycloak-init instead
platform.keycloak.client-id=$PLATFORM_CLIENT_ID
platform.keycloak.client-secret=$PLATFORM_SECRET
EOF
mv "$PLATFORM_OUT_DIR/platform.properties.tmp" "$PLATFORM_OUT_DIR/platform.properties"
# readable by the platform-service uid only; its volume is not mounted by any other service
chown "$PLATFORM_OWNER_UID:$PLATFORM_OWNER_UID" "$PLATFORM_OUT_DIR/platform.properties" 2>/dev/null || true
chmod 400 "$PLATFORM_OUT_DIR/platform.properties"
log "secret of $PLATFORM_CLIENT_ID written to $PLATFORM_OUT_DIR/platform.properties"
log "done"
