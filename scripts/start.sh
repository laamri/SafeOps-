#!/usr/bin/env bash
# Starts the whole Tiko stack with one command (Linux, macOS, Git Bash, CI).
#
#   1. Creates .env from .env.example, or completes it: a missing key is added, and a value still
#      equal to a "replace-with-..." placeholder gets a random secret. A value you have set is
#      NEVER changed. No secret is printed.
#   2. Builds and starts every container (docker compose up -d --build --wait).
#
# The system starts EMPTY: no organization, no user, no ticket.
#   scripts/start.sh           start (keeps existing data)
#   scripts/start.sh --fresh   delete this stack's containers and data volumes first
set -euo pipefail
cd "$(dirname "$0")/.."

secret() { local s; s="$(head -c 600 /dev/urandom | LC_ALL=C tr -dc 'A-Za-z0-9')"; printf '%s' "${s:0:40}"; }

touch .env
# appended keys must start on a line of their own
if [ -s .env ] && [ -n "$(tail -c1 .env)" ]; then echo >> .env; fi
added=0; generated=0
while IFS= read -r line || [ -n "$line" ]; do
  [[ "$line" =~ ^([A-Z0-9_]+)=(.*)$ ]] || continue
  key="${BASH_REMATCH[1]}"; example="${BASH_REMATCH[2]}"
  current="$(grep -E "^${key}=" .env | head -n1 | cut -d= -f2- || true)"
  if ! grep -qE "^${key}=" .env; then
    if [[ "$example" == replace-with-* ]]; then value="$(secret)"; generated=$((generated + 1)); else value="$example"; fi
    printf '%s=%s\n' "$key" "$value" >> .env; added=$((added + 1))
  elif [[ "$example" == replace-with-* && "$current" == replace-with-* ]]; then
    value="$(secret)"
    sed -i.bak "s|^${key}=.*|${key}=${value}|" .env && rm -f .env.bak
    generated=$((generated + 1))
  fi
done < .env.example
echo ".env ready ($added key(s) added, $generated secret(s) generated; existing values kept, nothing printed)."

if [ "${1:-}" = "--fresh" ]; then
  echo "Deleting this stack's containers and data volumes (--fresh)..."
  docker compose down -v --remove-orphans
fi

docker compose up -d --build --wait

value() { local v="${!1:-}"; [ -n "$v" ] || v="$(grep -E "^$1=" .env | head -n1 | cut -d= -f2-)"; echo "${v:-$2}"; }
echo
echo "Tiko is up."
echo "  Web app        http://localhost:$(value FRONTEND_PORT 3000)        (start with /signup)"
echo "  API gateway    http://localhost:$(value GATEWAY_PORT 8888)"
echo "  Keycloak       http://localhost:$(value KEYCLOAK_PORT 8080)        (admin user: KC_ADMIN in .env)"
echo "  Smoke test     scripts/smoke.sh"
