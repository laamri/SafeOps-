#!/usr/bin/env bash
# Creates the FIRST SUPER_ADMIN of the platform, once. No default password.
#
#   export SUPER_ADMIN_EMAIL=you@example.com
#   export SUPER_ADMIN_PASSWORD='a long password'      # 12+ characters, kept out of the history if you can
#   export SUPER_ADMIN_NAME='Your Name'                # optional
#   scripts/create-super-admin.sh
#
# The values are passed to the container from YOUR environment (docker -e NAME, without the
# value), so they never appear on a command line, in .env or in a file. The stack must be running.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${SUPER_ADMIN_EMAIL:?set SUPER_ADMIN_EMAIL}"
: "${SUPER_ADMIN_PASSWORD:?set SUPER_ADMIN_PASSWORD (no default)}"
export SUPER_ADMIN_NAME="${SUPER_ADMIN_NAME:-Super Admin}"

set +e
docker compose run --rm --no-deps -e SUPER_ADMIN_EMAIL -e SUPER_ADMIN_PASSWORD -e SUPER_ADMIN_NAME \
  organization-service --platform.bootstrap.super-admin=true --spring.main.web-application-type=none \
  --platform.billing.scheduler-enabled=false
code=$?
set -e
case "$code" in
  0) echo "SUPER_ADMIN created. Sign in at the web app with that e-mail." ;;
  3) echo "A SUPER_ADMIN already exists: nothing created." ;;
  2) echo "SUPER_ADMIN_EMAIL and SUPER_ADMIN_PASSWORD (12+ characters) are required." ;;
  *) echo "The bootstrap failed (exit $code): see the output above." ;;
esac
exit "$code"
