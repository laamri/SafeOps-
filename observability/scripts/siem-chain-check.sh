#!/usr/bin/env bash
# Checks the security chain end to end, without changing anything:
#   1. Falco -> Falcosidekick -> Wazuh: posts a Falco-format event "SIEM chain health check" (priority Debug, so
#      Discord filters it out; POST /test is NOT used: Falcosidekick always sends it to Discord), waits for Wazuh
#      rule 100113 with the event's unique token, and checks that the Discord counter did not move.
#   2. Falcosidekick outputs: error counters per destination (syslog = Wazuh).
#   3. alloy-node -> Wazuh (Keycloak events, 401): age of the last alert of groups keycloak and api_gateway.
#   4. Wazuh manager: events received and decoded by analysisd.
# Usage: observability/scripts/siem-chain-check.sh      (Git Bash on Windows, kubectl and docker in PATH)
# Exit code: 0 = chain OK, 1 = at least one failure. Prints no secret.
set -uo pipefail
export MSYS_NO_PATHCONV=1
WAZUH="${WAZUH_MANAGER:-single-node-wazuh.manager-1}"
NS="${FALCO_NAMESPACE:-falco}"
PORT="${LOCAL_PORT:-12811}"
WAIT="${WAIT_SECONDS:-30}"
FAIL=0
ok()  { echo "OK    $*"; }
ko()  { echo "ÉCHEC $*"; FAIL=1; }
info(){ echo "INFO  $*"; }

# Falcosidekick Service found by label, not by name
SVC=$(kubectl get svc -n "$NS" -l app.kubernetes.io/name=falcosidekick -o jsonpath='{.items[0].metadata.name}' 2>/dev/null)
[ -n "$SVC" ] || { ko "aucun Service Falcosidekick (label app.kubernetes.io/name=falcosidekick) dans $NS"; exit 1; }
docker inspect -f '{{.State.Running}}' "$WAZUH" 2>/dev/null | grep -q true || { ko "conteneur $WAZUH arrêté ou absent"; exit 1; }

kubectl port-forward -n "$NS" "svc/$SVC" "$PORT:2801" --address 127.0.0.1 >/dev/null 2>&1 &
PF=$!
trap 'kill $PF 2>/dev/null' EXIT
READY=""
for _ in $(seq 1 30); do
  kill -0 $PF 2>/dev/null || { kubectl port-forward -n "$NS" "svc/$SVC" "$PORT:2801" --address 127.0.0.1 >/dev/null 2>&1 & PF=$!; }
  [ "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PORT/healthz")" = 200 ] && { READY=1; break; }
  sleep 1
done
[ -n "$READY" ] || { ko "port-forward vers $SVC impossible sur 127.0.0.1:$PORT (port déjà pris ? LOCAL_PORT=...)"; exit 1; }

# 1. test event, end to end. Not POST /test: Falcosidekick sends its "Test rule" to Discord whatever
#    discord.minimumpriority says. A normal Falco-format event of priority Debug, posted on /, goes through the same
#    outputs (syslog to Wazuh, Loki) and is filtered out of Discord (minimumpriority warning).
discord_ok() { curl -s "http://127.0.0.1:$PORT/metrics" | grep '^falcosecurity_falcosidekick_outputs_total' \
  | grep 'destination="discord"' | grep 'status="ok"' | awk '{s+=$2} END {print s+0}'; }
D0=$(discord_ok)
TOKEN="siem-check-$(date -u +%Y%m%d%H%M%S)-$$"
NOW=$(date -u +%Y-%m-%dT%H:%M:%S.000000000Z)
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "http://127.0.0.1:$PORT/" -H 'Content-Type: application/json' \
  -d "{\"output\":\"SIEM chain health check $TOKEN\",\"priority\":\"Debug\",\"rule\":\"SIEM chain health check\",\"time\":\"$NOW\",\"source\":\"siem-chain-check\",\"output_fields\":{\"proc.name\":\"siem-chain-check\"},\"hostname\":\"siem-chain-check\"}")
[ "$CODE" = 200 ] || ko "POST / de Falcosidekick a répondu $CODE"
FOUND=""
for _ in $(seq 1 "$WAIT"); do
  FOUND=$(docker exec "$WAZUH" sh -c "grep '$TOKEN' /var/ossec/logs/alerts/alerts.json | grep '\"id\":\"100113\"' | tail -1" 2>/dev/null \
          | grep -o '"timestamp":"[^"]*"' | cut -d'"' -f4)
  [ -n "$FOUND" ] && break
  sleep 1
done
if [ -n "$FOUND" ]; then ok "Falco → Falcosidekick → Wazuh : alerte 100113 reçue pour $TOKEN ($FOUND)"; else
  ko "Falco → Falcosidekick → Wazuh : pas d'alerte 100113 pour $TOKEN en ${WAIT}s. Lancer observability/scripts/wazuh-kind-network.sh"; fi
D1=$(discord_ok)
if [ "$D1" = "$D0" ]; then ok "Discord non notifié par le test (compteur discord ok inchangé : $D0)"; else
  ko "le test a notifié Discord (compteur $D0 -> $D1)"; fi

# 2. Falcosidekick output counters (of the pod behind the port-forward only: with 2 replicas, Mimir alert
#    FalcosidekickOutputErrors covers every pod)
M=$(curl -s "http://127.0.0.1:$PORT/metrics" | grep '^falcosecurity_falcosidekick_outputs_total')
for DEST in syslog loki discord; do
  E=$(echo "$M" | grep "destination=\"$DEST\"" | grep 'status="error"' | awk '{s+=$2} END {print s+0}')
  O=$(echo "$M" | grep "destination=\"$DEST\"" | grep 'status="ok"' | awk '{s+=$2} END {print s+0}')
  if [ "${E%.*}" -gt 0 ]; then ko "Falcosidekick → $DEST : $E envoi(s) en échec depuis le démarrage du pod ($O ok)"; else ok "Falcosidekick → $DEST : $O envoi(s) ok, 0 échec"; fi
done

# 3. alloy-node -> Wazuh: last alerts of the log-based groups (they only exist if such events happened)
for G in keycloak api_gateway; do
  L=$(docker exec "$WAZUH" sh -c "grep '\"groups\":\[\"local\",\"$G\"' /var/ossec/logs/alerts/alerts.json | tail -1" 2>/dev/null | grep -o '"timestamp":"[^"]*"' | cut -d'"' -f4)
  if [ -n "$L" ]; then info "dernière alerte du groupe $G aujourd'hui : $L"; else info "aucune alerte du groupe $G aujourd'hui (normal s'il n'y a eu ni échec de connexion ni 401)"; fi
done

# 4. analysisd counters
docker exec "$WAZUH" sh -c "grep -E \"^(events_received|total_events_decoded|events_dropped)=\" /var/ossec/var/run/wazuh-analysisd.state" 2>/dev/null \
  | tr -d "'" | while IFS='=' read -r K V; do info "analysisd $K = $V"; done

[ "$FAIL" = 0 ] && echo "RÉSULTAT : chaîne SIEM OK" || echo "RÉSULTAT : chaîne SIEM en échec"
exit "$FAIL"
