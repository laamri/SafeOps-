#!/usr/bin/env bash
# EKS/kind bootstrap, using the existing kcadm CLI. No credential/cache files.
set +x
set +v
set -Eeuo pipefail
umask 077
fail() { echo '[keycloak-init] stopped; sensitive response details suppressed' >&2; exit 1; }
trap fail ERR
: "${KC_ADMIN:?}" "${KC_ADMIN_PASSWORD:?}" "${BACKEND_CLIENT_SECRET:?}" "${PLATFORM_CLIENT_SECRET:?}"
KC_URL=${KC_URL:-http://keycloak:8080}
REALM=${REALM:-tiko}
FRONTEND_ORIGINS=${FRONTEND_ORIGINS:-http://localhost:3000,http://localhost:5173}
API_AUDIENCE=${API_AUDIENCE:-tiko-api}
BACKEND_CLIENT_ID=${BACKEND_CLIENT_ID:-tiko-backend}
PLATFORM_CLIENT_ID=${PLATFORM_CLIENT_ID:-tiko-platform}
KCADM=${KCADM:-/opt/keycloak/bin/kcadm.sh}
[[ "$REALM:$BACKEND_CLIENT_ID:$PLATFORM_CLIENT_ID:$API_AUDIENCE" =~ ^[A-Za-z0-9_.:-]+$ ]] || fail
[[ "$BACKEND_CLIENT_SECRET" =~ ^[A-Za-z0-9_-]{16,}$ && "$PLATFORM_CLIENT_SECRET" =~ ^[A-Za-z0-9_-]{16,}$ ]] || fail
# Supported by the pinned Keycloak version. Never turn this into --password.
export KC_CLI_PASSWORD=$KC_ADMIN_PASSWORD
kc() { "$KCADM" "$@" --no-config --server "$KC_URL" --realm master --user "$KC_ADMIN" 2>/dev/null; }
log() { printf '[keycloak-init] %s\n' "$*"; }
# Builtins only: no external process gets a sensitive value as an argument.
quote() {
  local value=$1
  [[ ! "$value" =~ [[:cntrl:]] ]] || fail
  value=${value//\\/\\\\}; value=${value//\"/\\\"}
  printf '"%s"' "$value"
}
list() {
  local suffix=$1 origin first=1
  printf '['
  for origin in ${FRONTEND_ORIGINS//,/ }; do
    [ "$first" = 1 ] || printf ','
    quote "$origin$suffix"; first=0
  done
  printf ']'
}
ready=0
for attempt in $(seq 1 60); do
  if kc get serverinfo >/dev/null; then ready=1; break; fi
  log 'waiting for authenticated Keycloak readiness'
  sleep 3
done
[ "$ready" = 1 ] || fail

client_uuid() {
  kc get clients -r "$REALM" -q "clientId=$1" --fields id --format csv --noquotes | head -n1 | tr -d '\r'
}
ensure_client() {
  local id
  id=$(client_uuid "$1")
  if [ -z "$id" ]; then
    printf '%s' "$2" | kc create clients -r "$REALM" -f - >/dev/null
  else
    printf '%s' "$2" | kc update "clients/$id" -r "$REALM" -f - >/dev/null
  fi
}
if ! kc get "realms/$REALM" >/dev/null; then
  printf '{"realm":%s,"enabled":true}' "$(quote "$REALM")" | kc create realms -f - >/dev/null
fi
# Explicitly exclude representations from admin audit details; keep event auditing.
printf '%s' '{"displayName":"Connexion","displayNameHtml":"Connexion","registrationAllowed":true,"loginWithEmailAllowed":true,"verifyEmail":true,"resetPasswordAllowed":true,"bruteForceProtected":true,"accessTokenLifespan":300,"ssoSessionIdleTimeout":1800,"sslRequired":"external","adminEventsDetailsEnabled":false}' |
  kc update "realms/$REALM" -f - >/dev/null
if [[ -n "${TIKO_SMTP_HOST:-}" && -n "${TIKO_MAIL_FROM:-}" ]]; then
  smtp="{\"smtpServer\":{\"host\":$(quote "$TIKO_SMTP_HOST"),\"port\":$(quote "${TIKO_SMTP_PORT:-587}"),\"from\":$(quote "$TIKO_MAIL_FROM"),\"auth\":$(quote "${TIKO_SMTP_AUTH:-true}"),\"starttls\":$(quote "${TIKO_SMTP_STARTTLS:-true}"),\"user\":$(quote "${TIKO_SMTP_USER:-}"),\"password\":$(quote "${TIKO_SMTP_PASSWORD:-}")}}"
else
  # Do not leave a stale real SMTP configuration on a retaining demo rerun.
  smtp='{"smtpServer":{}}'
fi
printf '%s' "$smtp" | kc update "realms/$REALM" -f - >/dev/null
unset smtp

logout=''
for origin in ${FRONTEND_ORIGINS//,/ }; do logout+="${logout:+##}$origin/##$origin/auth/return"; done
frontend="{\"clientId\":\"frontend\",\"name\":\"Tiko web\",\"enabled\":true,\"protocol\":\"openid-connect\",\"publicClient\":true,\"standardFlowEnabled\":true,\"implicitFlowEnabled\":false,\"directAccessGrantsEnabled\":false,\"serviceAccountsEnabled\":false,\"frontchannelLogout\":true,\"rootUrl\":$(quote "${FRONTEND_ORIGINS%%,*}"),\"baseUrl\":\"/auth/return\",\"redirectUris\":$(list '/auth/return'),\"webOrigins\":$(list ''),\"attributes\":{\"pkce.code.challenge.method\":\"S256\",\"post.logout.redirect.uris\":$(quote "$logout")}}"
ensure_client frontend "$frontend"
unset frontend
for client in "$BACKEND_CLIENT_ID" "$PLATFORM_CLIENT_ID"; do
  if [ "$client" = "$BACKEND_CLIENT_ID" ]; then value=$BACKEND_CLIENT_SECRET; else value=$PLATFORM_CLIENT_SECRET; fi
  payload="{\"clientId\":$(quote "$client"),\"enabled\":true,\"protocol\":\"openid-connect\",\"publicClient\":false,\"clientAuthenticatorType\":\"client-secret\",\"standardFlowEnabled\":false,\"implicitFlowEnabled\":false,\"directAccessGrantsEnabled\":false,\"serviceAccountsEnabled\":true,\"secret\":$(quote "$value")}"
  ensure_client "$client" "$payload"
  unset payload value
  id=$(client_uuid "$client")
  # Read back in memory only, rather than creating gateway/platform files in this Job.
  response=$(kc get "clients/$id/client-secret" -r "$REALM")
  value=$(printf '%s' "$response" | sed -n 's/.*"value"[[:space:]]*:[[:space:]]*"\([A-Za-z0-9_-]*\)".*/\1/p')
  [[ "$value" =~ ^[A-Za-z0-9_-]{16,}$ ]] || fail
  if [ "$client" = "$BACKEND_CLIENT_ID" ]; then [ "$value" = "$BACKEND_CLIENT_SECRET" ] || fail
  else [ "$value" = "$PLATFORM_CLIENT_SECRET" ] || fail; fi
  unset value response
 done
for role in view-users manage-users query-groups view-clients manage-clients; do
  kc add-roles -r "$REALM" --uusername "service-account-$PLATFORM_CLIENT_ID" --cclientid realm-management --rolename "$role" >/dev/null
done
for client in frontend "$BACKEND_CLIENT_ID"; do
  id=$(client_uuid "$client")
  if ! kc get "clients/$id/protocol-mappers/models" -r "$REALM" --fields name --format csv --noquotes |
       tr -d '\r' | grep -qx "audience-$API_AUDIENCE"; then
    payload="{\"name\":$(quote "audience-$API_AUDIENCE"),\"protocol\":\"openid-connect\",\"protocolMapper\":\"oidc-audience-mapper\",\"config\":{\"included.custom.audience\":$(quote "$API_AUDIENCE"),\"access.token.claim\":\"true\",\"id.token.claim\":\"false\"}}"
    printf '%s' "$payload" | kc create "clients/$id/protocol-mappers/models" -r "$REALM" -f - >/dev/null
    unset payload
  fi
done
unset KC_CLI_PASSWORD KC_ADMIN_PASSWORD BACKEND_CLIENT_SECRET PLATFORM_CLIENT_SECRET TIKO_SMTP_PASSWORD
log 'realm, clients and permissions verified; no credential files written'
