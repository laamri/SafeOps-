#!/usr/bin/env bash
# AWS CLI container. Only a confirmed zero-version container gets a new password.
# Existing passwords are retained; a new RDS endpoint refreshes metadata only.
set +x
set -Eeuo pipefail
umask 077
export AWS_PAGER=""

: "${DB_INSTANCE:?}" "${SECRET_PREFIX:?}" "${DATABASES:?}"

work=${WORK_DIR:-/work} # /work is a private memory-backed emptyDir in job.yaml
fail() { printf 'db-setup: failure at line %s; sensitive details suppressed\n' "${BASH_LINENO[0]}" >&2; exit 1; }
trap fail ERR
[ -d "$work" ] || fail
aws_read() { aws "$@" 2>/dev/null; }
json() { jq "$@" 2>/dev/null; }

instance=$(aws_read rds describe-db-instances --db-instance-identifier "$DB_INSTANCE" --query 'DBInstances[0]' --output json)
host=$(json -er '.Endpoint.Address' <<<"$instance")
port=$(json -er '.Endpoint.Port' <<<"$instance")
master_secret=$(json -er '.MasterUserSecret.SecretArn' <<<"$instance")

# Secret JSON enters jq through stdin, never --arg or process arguments.
aws_read secretsmanager get-secret-value --secret-id "$master_secret" --query SecretString --output text |
  json -er --arg host "$host" --arg port "$port" \
    'select((.username|type)=="string" and (.password|type)=="string" and (.password|length)>0) |
     @sh "export PGHOST=\($host) PGPORT=\($port) PGUSER=\(.username) PGPASSWORD=\(.password)"' >"$work/master.env"

for entry in $DATABASES; do
  [[ "$entry" =~ ^[a-z][a-z0-9_-]*:[a-z][a-z0-9_]*:[a-z][a-z0-9_]*$ ]] || fail
  IFS=: read -r key name user <<<"$entry"
  secret="$SECRET_PREFIX/$key"

  # Access denied, a missing container, malformed data or an unlabeled version
  # must stop. Never infer emptiness from a GetSecretValue error string.
  aws_read secretsmanager describe-secret --secret-id "$secret" >/dev/null
  listing=$(aws_read secretsmanager list-secret-version-ids --secret-id "$secret" --include-deprecated --output json)
  count=$(json -er '.Versions | select(type=="array") | length' <<<"$listing")
  if [ "$count" = 0 ]; then
    password=$(head -c 32 /dev/urandom | od -An -vtx1 | tr -d ' \n')
    [ "${#password}" = 64 ] || fail
    current=$(json -Rn '{password: input}' <<<"$password")
    unset password
    previous='{}'
  else
    version=$(json -er '[.Versions[] | select((.VersionStages // []) | index("AWSCURRENT"))] |
      select(length==1) | .[0].VersionId' <<<"$listing")
    current=$(aws_read secretsmanager get-secret-value --secret-id "$secret" --version-id "$version" --query SecretString --output text)
    # A changed database/user is a migration, not a reason to generate a password.
    json -e --arg dbname "$name" --arg username "$user" '
      type=="object" and (keys == ["dbname","engine","host","password","port","username"]) and
      .engine=="postgres" and .dbname==$dbname and .username==$username and
      (.host|type)=="string" and (.port|type)=="number" and
      (.password|type)=="string" and (.password|length)>=32' <<<"$current" >/dev/null
    previous=$current
  fi

  login=$(json -c --arg host "$host" --argjson port "$port" --arg dbname "$name" --arg username "$user" \
    '. + {engine:"postgres", host:$host, port:$port, dbname:$dbname, username:$username} |
     {engine,host,port,dbname,username,password}' <<<"$current")
  if [ "$(json -cS . <<<"$previous")" != "$(json -cS . <<<"$login")" ]; then
    latest=$(aws_read secretsmanager list-secret-version-ids --secret-id "$secret" --include-deprecated --output json)
    [ "$(json -cS '.Versions' <<<"$latest")" = "$(json -cS '.Versions' <<<"$listing")" ] || fail
    # File path only in argv; the file is private tmpfs, not a host file or log.
    printf '%s' "$login" >"$work/login.json"
    aws_read secretsmanager put-secret-value --secret-id "$secret" --secret-string "file://$work/login.json" >/dev/null
    rm -f "$work/login.json"
    observed=$(aws_read secretsmanager get-secret-value --secret-id "$secret" --query SecretString --output text)
    [ "$(json -cS . <<<"$observed")" = "$(json -cS . <<<"$login")" ] || fail
    echo "$secret: written"
  else
    echo "$secret: unchanged"
  fi

  json -r '@sh "export APP_DB_NAME=\(.dbname) APP_DB_USER=\(.username) APP_DB_PASSWORD=\(.password)"' \
    <<<"$login" >"$work/$key.db.env"
done
