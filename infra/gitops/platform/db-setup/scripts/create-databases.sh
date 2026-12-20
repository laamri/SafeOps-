#!/usr/bin/env bash
# Runs in the postgres image, after fetch-logins.sh. Creates one database and one limited user per service.
# Can run again: it creates what is missing and sets the passwords of Secrets Manager.
set +x
set -Eeuo pipefail
fail() { echo 'db-setup: database operation failed; sensitive details suppressed' >&2; exit 1; }
trap fail ERR

# The Job must authenticate the server, not merely encrypt an arbitrary endpoint.
[ "${PGSSLMODE:-}" = verify-full ] && [ -r "${PGSSLROOTCERT:-}" ] || fail

source /work/master.env

for login in /work/*.db.env; do
  (
    # shellcheck disable=SC1090
    source "$login"
    echo "database $APP_DB_NAME, user $APP_DB_USER"
    # SQL can contain passwords. Suppress raw client errors, including failed SQL.
    # RDS server-side logging must be reviewed separately before deployment.
    psql --dbname postgres --no-psqlrc --quiet --set=ON_ERROR_STOP=1 >/dev/null 2>&1 <<'SQL'
-- Stop before any password-bearing statement if server logging has drifted.
-- Do not disable pgAudit here: an enabled audit extension needs reviewed redaction.
DO $$
BEGIN
  IF current_setting('log_statement') <> 'none'
     OR current_setting('log_min_duration_statement') <> '-1'
     OR current_setting('log_min_duration_sample') <> '-1'
     OR current_setting('log_statement_sample_rate') <> '0'
     OR current_setting('log_min_error_statement') <> 'panic'
     OR current_setting('log_parameter_max_length') <> '0'
     OR current_setting('log_parameter_max_length_on_error') <> '0'
     OR current_setting('log_error_verbosity') <> 'terse'
     OR coalesce(current_setting('pgaudit.log', true), '') NOT IN ('', 'none') THEN
    RAISE EXCEPTION 'Unsafe credential bootstrap logging configuration';
  END IF;
END $$;

\getenv app_db_name APP_DB_NAME
\getenv app_db_user APP_DB_USER
\getenv app_db_password APP_DB_PASSWORD

SELECT format('CREATE ROLE %I', :'app_db_user')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'app_db_user')
\gexec

SELECT format('ALTER ROLE %I WITH LOGIN PASSWORD %L', :'app_db_user', :'app_db_password')
\gexec

-- The RDS master user is not a superuser: since PostgreSQL 16 it must be a member of a role, with the SET
-- option, before it can give that role a database.
SELECT format('GRANT %I TO CURRENT_USER WITH INHERIT TRUE, SET TRUE', :'app_db_user')
\gexec

SELECT format('CREATE DATABASE %I OWNER %I', :'app_db_name', :'app_db_user')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'app_db_name')
\gexec

-- By default every user may connect to every database: only the owner keeps this right.
SELECT format('REVOKE ALL ON DATABASE %I FROM PUBLIC', :'app_db_name')
\gexec
SQL
  )
done

psql --dbname postgres --no-psqlrc --quiet --set=ON_ERROR_STOP=1 --command 'REVOKE ALL ON DATABASE postgres FROM PUBLIC' >/dev/null 2>&1
echo "done"
