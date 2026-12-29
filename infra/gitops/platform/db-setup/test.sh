#!/usr/bin/env bash
# Local test of the setup job, with Docker only and no AWS account:  bash infra/gitops/platform/db-setup/test.sh
# Secrets Manager and the RDS API are simulated by moto. PostgreSQL is real, with TLS, and its master user is
# limited like the RDS one (CREATEDB and CREATEROLE, not a superuser).
# Not covered: EKS Pod Identity, the IAM policy, the security groups.
set -Eeuo pipefail
export MSYS_NO_PATHCONV=1 # Git Bash on Windows

cd "$(dirname "$0")"
here=$(pwd -W 2>/dev/null || pwd)
id="db-setup-test-$$"
aws_image=$(sed -n 's/.*image: \(.*aws-cli:.*\)/\1/p' job.yaml)
pg_image=$(sed -n 's/.*image: \(postgres:.*\)/\1/p' job.yaml)
databases=$(sed -n '/name: DATABASES/{n;s/.*value: //p}' job.yaml)

cleanup() {
  docker rm --force "$id-moto" "$id-pg" >/dev/null 2>&1 || true
  docker volume rm "$id-work" "$id-tls" >/dev/null 2>&1 || true
  docker network rm "$id" >/dev/null 2>&1 || true
}
trap cleanup EXIT

failures=0
check() { # <label> <expected> <actual>
  if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: expected '$2', got '$3'"; failures=$((failures + 1)); fi
}

docker network create "$id" >/dev/null
docker volume create "$id-work" >/dev/null
docker volume create "$id-tls" >/dev/null
docker run --rm --user 0 -v "$id-work:/work" -v "$id-tls:/tls" "$pg_image" sh -c 'chown 70:70 /work /tls && chmod 700 /work'

# ---- simulated AWS
docker run -d --name "$id-moto" --network "$id" --network-alias moto -v "$id-tls:/tls" motoserver/moto:5.2.6 >/dev/null
aws_env=(-e AWS_ENDPOINT_URL=http://moto:5000 -e AWS_ACCESS_KEY_ID=test -e AWS_SECRET_ACCESS_KEY=test -e AWS_REGION=eu-north-1)
aws() { docker run --rm --network "$id" "${aws_env[@]}" "$aws_image" "$@"; }
for _ in $(seq 30); do aws sts get-caller-identity >/dev/null 2>&1 && break; sleep 1; done

aws rds create-db-instance --db-instance-identifier tiko --engine postgres --db-instance-class db.t4g.micro \
  --allocated-storage 20 --master-username tiko_admin --manage-master-user-password --port 5432 >/dev/null
host=$(aws rds describe-db-instances --db-instance-identifier tiko --query 'DBInstances[0].Endpoint.Address' --output text)
master_secret=$(aws rds describe-db-instances --db-instance-identifier tiko --query 'DBInstances[0].MasterUserSecret.SecretArn' --output text)
# quotes, spaces and $ must survive the way from the secret to psql
master_password='m4ster $HOME "quoted" it'"'"'s'
master_json='{"username":"tiko_admin","password":"m4ster $HOME \"quoted\" it'"'"'s"}'
aws secretsmanager put-secret-value --secret-id "$master_secret" --secret-string "$master_json" >/dev/null
for entry in $databases; do aws secretsmanager create-secret --name "tiko/db/${entry%%:*}" >/dev/null; done

# ---- PostgreSQL under the RDS host name, TLS required
docker exec -i --user 0 -e TEST_PG_HOST="$host" "$id-moto" python - <<'PY'
import datetime, os
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID
key = ec.generate_private_key(ec.SECP256R1())
name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "db-setup-test")])
now = datetime.datetime.now(datetime.timezone.utc)
cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
        .serial_number(1).add_extension(x509.SubjectAlternativeName([x509.DNSName(os.environ["TEST_PG_HOST"])]), critical=False).not_valid_before(now - datetime.timedelta(days=1))
        .not_valid_after(now + datetime.timedelta(days=1)).sign(key, hashes.SHA256()))
open("/tls/server.crt", "wb").write(cert.public_bytes(serialization.Encoding.PEM))
open("/tls/server.key", "wb").write(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
for path in ("/tls/server.crt", "/tls/server.key"):
    os.chown(path, 70, 70); os.chmod(path, 0o600)
PY
docker run -d --name "$id-pg" --network "$id" --network-alias "$host" -v "$id-tls:/tls:ro" \
  -e POSTGRES_PASSWORD=superuser-not-used-by-the-job -e MASTER_PASSWORD="$master_password" "$pg_image" \
  -c ssl=on -c ssl_cert_file=/tls/server.crt -c ssl_key_file=/tls/server.key \
  -c log_statement=none -c log_min_duration_statement=-1 -c log_min_duration_sample=-1 \
  -c log_statement_sample_rate=0 -c log_min_error_statement=panic -c log_parameter_max_length=0 \
  -c log_parameter_max_length_on_error=0 -c log_error_verbosity=terse >/dev/null
for _ in $(seq 60); do docker exec "$id-pg" pg_isready -q -h 127.0.0.1 && break; sleep 1; done
docker exec -i "$id-pg" psql -U postgres -q -v ON_ERROR_STOP=1 <<'SQL'
\getenv master_password MASTER_PASSWORD
CREATE ROLE tiko_admin LOGIN CREATEDB CREATEROLE PASSWORD :'master_password';
ALTER DATABASE postgres OWNER TO tiko_admin;
SQL
docker exec "$id-pg" sh -c 'sed -i "s/^host all all all/hostssl all all all/" "$PGDATA/pg_hba.conf" && psql -U postgres -qAtc "SELECT pg_reload_conf()"' >/dev/null

# ---- the two containers of the job, with the same restrictions
locked=(--rm --network "$id" --user 70:70 --read-only --cap-drop ALL --security-opt no-new-privileges -v "$here/scripts:/scripts:ro" -v "$id-work:/work")
fetch() {
  docker run "${locked[@]}" "${aws_env[@]}" -e HOME=/work -e DB_INSTANCE=tiko -e SECRET_PREFIX=tiko/db \
    -e DATABASES="${1:-$databases}" --entrypoint bash "$aws_image" /scripts/fetch-logins.sh
}
create() { docker run "${locked[@]}" -v "$id-tls:/tls:ro" -e PGSSLROOTCERT=/tls/server.crt -e PGSSLMODE=verify-full "$pg_image" bash /scripts/create-databases.sh; }
secret() { aws secretsmanager get-secret-value --secret-id "tiko/db/$1" --query SecretString --output text; }
as() { # <secret key> <database> <sql>: query with the login stored in Secrets Manager
  docker run --rm --network "$id" -v "$id-tls:/tls:ro" -e PGSSLROOTCERT=/tls/server.crt -e PGSSLMODE=verify-full -e PGHOST="$host" -e PGUSER="$(user_of "$1")" -e PGPASSWORD="$(password_of "$1")" \
    "$pg_image" psql -d "$2" -qAt -v ON_ERROR_STOP=1 -c "$3" 2>&1
}
password_of() { secret "$1" | sed 's/.*"password":"\([^"]*\)".*/\1/'; }
user_of() { secret "$1" | sed 's/.*"username":"\([^"]*\)".*/\1/'; }
superuser() { docker exec "$id-pg" psql -U postgres -d "${2:-postgres}" -qAtc "$1"; }

echo "== first run"
first=$(fetch && create) || { echo "$first"; echo "FAIL  first run"; exit 1; }
echo "$first"
check "4 databases created" "appointments keycloak platform tiko" \
  "$(superuser "SELECT string_agg(datname, ' ' ORDER BY datname) FROM pg_database WHERE NOT datistemplate AND datname <> 'postgres'")"
check "service users have no special right" "0" \
  "$(superuser "SELECT count(*) FROM pg_roles WHERE rolname IN ('platform','tiko','appointments','keycloak') AND (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)")"

for own in $databases; do
  IFS=: read -r key name _ <<<"$own"
  check "$key creates tables in its own database, over TLS" "t" \
    "$(as "$key" "$name" "CREATE TABLE kept (id int); INSERT INTO kept VALUES (1); SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()")"
  for other in $databases postgres:postgres:postgres; do
    IFS=: read -r _ other_name _ <<<"$other"
    [ "$other_name" = "$name" ] && continue
    case "$(as "$key" "$other_name" "SELECT 1" || true)" in
      *"permission denied for database"*) result=refused ;;
      *) result=open ;;
    esac
    check "$key cannot open $other_name" refused "$result"
  done
done

passwords=$(for entry in $databases; do password_of "${entry%%:*}"; done)
check "4 different generated passwords" "4" "$(sort -u <<<"$passwords" | grep -cE '^[0-9a-f]{64}$')"
check "no password in the job log" "0" "$(grep -cF -e "$master_password" -f <(echo "$passwords") <<<"$first" || true)"

echo "== second run"
second=$(fetch && create) || { echo "$second"; echo "FAIL  second run"; exit 1; }
check "secrets left unchanged" "4" "$(grep -c ': unchanged' <<<"$second")"
[ "$passwords" = "$(for entry in $databases; do password_of "${entry%%:*}"; done)" ] && kept=true || kept=false
check "passwords kept" true "$kept"
check "data kept" "1" "$(as platform platform "SELECT count(*) FROM kept")"

echo "== failure"
if fetch "unknown:unknown:unknown" >/dev/null 2>&1; then result=continued; else result=stopped; fi
check "a secret missing from Secrets Manager stops the job" stopped "$result"

[ "$failures" -eq 0 ] && echo "All checks passed" || { echo "$failures check(s) failed"; exit 1; }
