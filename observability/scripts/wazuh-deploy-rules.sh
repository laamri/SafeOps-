#!/usr/bin/env bash
# Deploys the local Wazuh rules and decoders of the repository (siem/) into the manager container, replacing the
# manual docker cp procedure.
#
# Idempotent: compares the sha256 of each repository file with the manager copy and changes nothing when they
# are identical. Otherwise: backs up the manager copies to a local folder outside the repository, copies the new
# files, validates the configuration (wazuh-analysisd -t, plus a wazuh-logtest smoke test), and restarts the
# manager ONLY if the validation passes. On a failed validation the backup is put back and nothing is restarted.
#
#   scripts/wazuh-deploy-rules.sh             deploy (only what differs)
#   scripts/wazuh-deploy-rules.sh --dry-run   show what would change, change nothing
#   scripts/wazuh-deploy-rules.sh --rollback  restore the latest backup, validate, restart
#
# Variables: WAZUH_CONTAINER (default single-node-wazuh.manager-1),
#            BACKUP_DIR (default $HOME/tiko-backups/wazuh-rules, outside the repository).
# The rules and decoders hold no secret; this script reads no Wazuh password or configuration file.
set -uo pipefail
export MSYS_NO_PATHCONV=1   # Git Bash on Windows: keep container paths as they are

cd "$(dirname "$0")/../.."  # repository root
WAZUH_CONTAINER="${WAZUH_CONTAINER:-single-node-wazuh.manager-1}"
BACKUP_DIR="${BACKUP_DIR:-$HOME/tiko-backups/wazuh-rules}"
MODE="deploy"
case "${1:-}" in
  "") ;;
  --dry-run) MODE="dry-run" ;;
  --rollback) MODE="rollback" ;;
  *) echo "usage: $0 [--dry-run | --rollback]"; exit 2 ;;
esac

# repository file -> path in the manager
FILES=("siem/local_rules.xml:/var/ossec/etc/rules/local_rules.xml"
       "siem/local_decoder.xml:/var/ossec/etc/decoders/local_decoder.xml")

ok()   { echo "OK    $*"; }
ko()   { echo "ECHEC $*"; }
info() { echo "INFO  $*"; }
dx()   { docker exec "$WAZUH_CONTAINER" "$@"; }

# docker.exe on Windows does not understand Git Bash paths (/c/Users/...) once MSYS_NO_PATHCONV is set
hostpath()   { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else echo "$1"; fi; }
# grep -q under pipefail can fail a pipeline that did match (SIGPIPE on the writer): read the whole output first
has()        { local out; out=$("${@:2}" 2>&1); grep -q -- "$1" <<<"$out"; }

remote_sha() { dx sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
local_sha()  { sha256sum "$1" | cut -d' ' -f1; }
rule_ids()   { grep -o -E '<rule id="[0-9]+"' | grep -o -E '[0-9]+' | sort -u; }

# copy one local file into the manager with the expected owner and mode
push() {
  docker cp "$(hostpath "$1")" "$WAZUH_CONTAINER:$2" >/dev/null \
    && dx chown wazuh:wazuh "$2" && dx chmod 660 "$2"
}

# configuration check, then a smoke test: the Falco health-check line must still match rule 100113
validate() {
  if dx /var/ossec/bin/wazuh-analysisd -t >/dev/null 2>&1; then
    ok "wazuh-analysisd -t : configuration, règles et décodeurs valides"
  else
    ko "wazuh-analysisd -t a échoué :"
    dx /var/ossec/bin/wazuh-analysisd -t 2>&1 | grep -i -E 'error|critical' | head -5
    return 1
  fi
  local line='2026-01-01T00:00:00Z falco-falcosidekick-check Falco[1]: {"output":"t","priority":"Debug","rule":"SIEM chain health check","time":"2026-01-01T00:00:00.000000000Z","output_fields":{},"hostname":"check","source":"syscall","tags":[]}'
  local out; out=$(printf '%s\n' "$line" | docker exec -i "$WAZUH_CONTAINER" /var/ossec/bin/wazuh-logtest 2>&1)
  if grep -q "id: '100113'" <<<"$out"; then
    ok "wazuh-logtest : la ligne de test Falco donne bien la règle 100113"
  else
    ko "wazuh-logtest : la ligne de test Falco ne donne pas la règle 100113"
    return 1
  fi
}

restart_manager() {
  # count of "Total rules enabled" lines before the restart: the new start adds one, read only that one
  local before; before=$(dx grep -c 'Total rules enabled' /var/ossec/logs/ossec.log 2>/dev/null || echo 0)
  info "redémarrage de $WAZUH_CONTAINER"
  docker restart "$WAZUH_CONTAINER" >/dev/null || { ko "redémarrage impossible"; return 1; }
  for _ in $(seq 1 45); do
    local now; now=$(dx grep -c 'Total rules enabled' /var/ossec/logs/ossec.log 2>/dev/null || echo 0)
    if [ "${now:-0}" -gt "${before:-0}" ] && has 'wazuh-analysisd is running' dx /var/ossec/bin/wazuh-control status; then
      local n; n=$(dx grep 'Total rules enabled' /var/ossec/logs/ossec.log | tail -1 | grep -o "'[0-9]*'")
      ok "manager redémarré, wazuh-analysisd tourne (règles chargées : $n)"
      return 0
    fi
    sleep 2
  done
  ko "wazuh-analysisd n'a pas rechargé ses règles 90 s après le redémarrage"
  return 1
}

# --- preconditions --------------------------------------------------------------------------------------------
docker inspect "$WAZUH_CONTAINER" >/dev/null 2>&1 || { ko "conteneur $WAZUH_CONTAINER introuvable"; exit 1; }
[ "$(docker inspect -f '{{.State.Running}}' "$WAZUH_CONTAINER")" = "true" ] || { ko "$WAZUH_CONTAINER est arrêté"; exit 1; }

# --- rollback -------------------------------------------------------------------------------------------------
if [ "$MODE" = "rollback" ]; then
  last=$(ls -1d "$BACKUP_DIR"/*/ 2>/dev/null | sort | tail -1)
  [ -n "$last" ] || { ko "aucune sauvegarde dans $BACKUP_DIR"; exit 1; }
  info "restauration de la sauvegarde $(basename "$last")"
  for f in "${FILES[@]}"; do
    src="$last$(basename "${f%%:*}")"; dst="${f#*:}"
    [ -f "$src" ] || { info "$(basename "$src") absent de la sauvegarde : non touché"; continue; }
    push "$src" "$dst" && ok "restauré : $dst" || { ko "copie de $src impossible"; exit 1; }
  done
  validate || { ko "la sauvegarde restaurée ne passe pas la validation : manager NON redémarré"; exit 1; }
  restart_manager || exit 1
  ok "retour arrière terminé"
  exit 0
fi

# --- compare --------------------------------------------------------------------------------------------------
changed=()
for f in "${FILES[@]}"; do
  src="${f%%:*}"; dst="${f#*:}"
  [ -f "$src" ] || { ko "$src introuvable dans le dépôt"; exit 1; }
  ls_=$(local_sha "$src"); rs=$(remote_sha "$dst")
  if [ "$ls_" = "$rs" ]; then
    ok "$src identique au manager (sha256 ${ls_:0:12}…)"
  else
    if [ -n "$rs" ]; then rshow="${rs:0:12}…"; else rshow="absent"; fi
    info "$src différent : dépôt ${ls_:0:12}…, manager $rshow"
    if [[ "$src" == *rules* ]]; then
      cur=$(dx cat "$dst" 2>/dev/null)
      add=$(comm -13 <(rule_ids <<<"$cur") <(rule_ids <"$src") | paste -sd' ')
      del=$(comm -23 <(rule_ids <<<"$cur") <(rule_ids <"$src") | paste -sd' ')
      info "  règles ajoutées : ${add:-aucune} ; retirées : ${del:-aucune}"
    fi
    info "  lignes : $(dx cat "$dst" 2>/dev/null | wc -l) sur le manager, $(wc -l <"$src") dans le dépôt"
    changed+=("$f")
  fi
done

if [ ${#changed[@]} -eq 0 ]; then
  ok "rien à déployer : le manager a déjà les fichiers du dépôt"
  exit 0
fi
if [ "$MODE" = "dry-run" ]; then
  info "--dry-run : ${#changed[@]} fichier(s) seraient sauvegardés, copiés, validés, puis le manager redémarré. Rien n'a été changé."
  exit 0
fi

# --- backup, copy, validate, restart --------------------------------------------------------------------------
stamp=$(date +%Y%m%d-%H%M%S); dir="$BACKUP_DIR/$stamp"
mkdir -p "$dir" || { ko "impossible de créer $dir"; exit 1; }
for f in "${changed[@]}"; do
  dst="${f#*:}"
  if ! dx test -f "$dst"; then info "$dst absent du manager : rien à sauvegarder"; continue; fi
  docker cp "$WAZUH_CONTAINER:$dst" "$(hostpath "$dir/$(basename "$dst")")" >/dev/null \
    && [ -s "$dir/$(basename "$dst")" ] && ok "sauvegarde : $dir/$(basename "$dst")" \
    || { ko "sauvegarde de $dst impossible : rien n'est copié"; exit 1; }
done

for f in "${changed[@]}"; do
  push "${f%%:*}" "${f#*:}" && ok "copié : ${f%%:*} -> ${f#*:}" || { ko "copie de ${f%%:*} impossible"; exit 1; }
done

if ! validate; then
  ko "validation échouée : remise en place de la sauvegarde, manager NON redémarré"
  for f in "${changed[@]}"; do
    b="$dir/$(basename "${f#*:}")"; [ -f "$b" ] && push "$b" "${f#*:}"
  done
  exit 1
fi
restart_manager || exit 1
for f in "${changed[@]}"; do
  [ "$(local_sha "${f%%:*}")" = "$(remote_sha "${f#*:}")" ] && ok "vérifié : ${f#*:} = dépôt" || ko "${f#*:} diffère encore du dépôt"
done
ok "déploiement terminé (sauvegarde : $dir ; retour arrière : $0 --rollback)"
