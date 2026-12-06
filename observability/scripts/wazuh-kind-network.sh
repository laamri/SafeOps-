#!/usr/bin/env bash
# Connects the Wazuh manager container to the Docker network of the kind cluster, so that Falcosidekick
# (namespace falco) can send its syslog JSON to it under the name single-node-wazuh.manager-1, then checks
# that Falcosidekick resolves and reaches it.
#
# Idempotent: does nothing when the container is already on the network.
#   scripts/wazuh-kind-network.sh            check only (default): changes nothing
#   scripts/wazuh-kind-network.sh --apply    connect the container if needed, then check
#
# Variables: WAZUH_CONTAINER (default single-node-wazuh.manager-1), KIND_NETWORK (default kind),
#            SYSLOG_PORT (default 514, UDP).
set -uo pipefail

WAZUH_CONTAINER="${WAZUH_CONTAINER:-single-node-wazuh.manager-1}"
KIND_NETWORK="${KIND_NETWORK:-kind}"
SYSLOG_PORT="${SYSLOG_PORT:-514}"
MODE="check"
[ "${1:-}" = "--apply" ] && MODE="apply"
fail=0

ok()  { echo "OK    $*"; }
ko()  { echo "ECHEC $*"; fail=1; }

# 1. the container and the network exist
docker inspect "$WAZUH_CONTAINER" >/dev/null 2>&1 || { ko "conteneur $WAZUH_CONTAINER introuvable"; exit 1; }
docker network inspect "$KIND_NETWORK" >/dev/null 2>&1 || { ko "réseau Docker $KIND_NETWORK introuvable"; exit 1; }
[ "$(docker inspect -f '{{.State.Running}}' "$WAZUH_CONTAINER")" = "true" ] && ok "$WAZUH_CONTAINER tourne" || ko "$WAZUH_CONTAINER est arrêté"

# 2. the container is on the kind network (connect it only with --apply)
on_network() { docker inspect -f "{{if index .NetworkSettings.Networks \"$KIND_NETWORK\"}}yes{{end}}" "$WAZUH_CONTAINER"; }
if [ "$(on_network)" = "yes" ]; then
  ok "$WAZUH_CONTAINER est déjà sur le réseau $KIND_NETWORK : rien à faire"
elif [ "$MODE" = "apply" ]; then
  docker network connect "$KIND_NETWORK" "$WAZUH_CONTAINER" && [ "$(on_network)" = "yes" ] \
    && ok "$WAZUH_CONTAINER connecté au réseau $KIND_NETWORK" || ko "connexion au réseau $KIND_NETWORK impossible"
else
  ko "$WAZUH_CONTAINER n'est pas sur le réseau $KIND_NETWORK (relancer avec --apply)"
fi

# 3. Falcosidekick resolves the name and can send to the syslog port (UDP: nc only checks the route, not a reply)
POD=$(kubectl get pod -n falco -l app.kubernetes.io/name=falcosidekick --field-selector=status.phase=Running \
        -o jsonpath='{.items[0].metadata.name}' 2>/dev/null)
if [ -z "$POD" ]; then
  ko "aucun pod falcosidekick en cours d'exécution"
else
  # IPv4 only: the kind network also gives an IPv6 address, which the pods cannot reach
  IP=$(kubectl exec -n falco "$POD" -- getent ahostsv4 "$WAZUH_CONTAINER" 2>/dev/null | awk '{print $1; exit}')
  [ -n "$IP" ] && ok "$POD résout $WAZUH_CONTAINER en $IP" || ko "$POD ne résout pas $WAZUH_CONTAINER"
  if [ -n "$IP" ]; then
    kubectl exec -n falco "$POD" -- ping -c 1 -W 2 "$IP" >/dev/null 2>&1 \
      && ok "$POD atteint $IP (ping)" || ko "$POD n'atteint pas $IP (ping)"
    kubectl exec -n falco "$POD" -- sh -c "nc -z -u -w 2 $IP $SYSLOG_PORT" >/dev/null 2>&1 \
      && ok "route UDP vers $IP:$SYSLOG_PORT ouverte" || ko "pas de route UDP vers $IP:$SYSLOG_PORT"
  fi
  # recent syslog errors in Falcosidekick
  errs=$(kubectl logs -n falco "$POD" --since=24h 2>/dev/null | grep -ci "syslog.*error")
  [ "$errs" = "0" ] && ok "aucune erreur Syslog dans les logs de $POD (24 h)" || ko "$errs erreur(s) Syslog dans les logs de $POD (24 h)"
fi

[ "$fail" = "0" ] && echo "RÉSULTAT : OK" || echo "RÉSULTAT : ÉCHEC"
exit "$fail"
