#!/usr/bin/env bash
# Builds every image as smartqueue/<service>:dev and loads it into the kind cluster tiko.
# Run from the repository root: bash k8s-local/load.sh
set -euo pipefail
cd "$(dirname "$0")/.."

CLUSTER="${CLUSTER:-tiko}"
KEYCLOAK_PORT="$(grep -E '^KEYCLOAK_PORT=' .env | head -n1 | cut -d= -f2-)"
KEYCLOAK_PORT="${KEYCLOAK_PORT:-8080}"

for service in api-gateway platform-service queue-service appointment-service; do
  docker build -t "smartqueue/$service:dev" -f "backend/$service/Dockerfile" backend
  kind load docker-image --name "$CLUSTER" "smartqueue/$service:dev"
done

docker build -t smartqueue/frontend:dev \
  --build-arg "VITE_KEYCLOAK_URL=http://localhost:$KEYCLOAK_PORT" \
  --build-arg VITE_KEYCLOAK_REALM=tiko \
  --build-arg VITE_KEYCLOAK_CLIENT_ID=frontend \
  frontend
kind load docker-image --name "$CLUSTER" smartqueue/frontend:dev

# dependencies: pulled on the host and loaded only into the nodes that do not have them yet. A tag
# already on a node is kept as it is: re-importing a multi-platform image (postgres) can fail in kind.
for image in postgres:17-alpine rabbitmq:4.1-management-alpine quay.io/keycloak/keycloak:26.7.5; do
  missing=()
  for node in $(kind get nodes --name "$CLUSTER"); do
    docker exec "$node" crictl inspecti "$image" >/dev/null 2>&1 || missing+=("$node")
  done
  if [ "${#missing[@]}" -eq 0 ]; then
    echo "$image already on every node of $CLUSTER: not loaded"
    continue
  fi
  docker image inspect "$image" >/dev/null 2>&1 || docker pull "$image"
  kind load docker-image --name "$CLUSTER" --nodes "$(IFS=,; echo "${missing[*]}")" "$image"
done
