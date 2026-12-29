#!/usr/bin/env bash
# Local test of session.sh, with Docker, kubectl and the AWS CLI, no AWS account:  bash infra/terraform/tests/session.test.sh
# Kubernetes is real (k3s), AWS is simulated by moto, Terraform is replaced by a stub that records its calls.
# Not covered: the real apply and destroy, the load balancers and the EBS volumes of AWS.
set -Eeuo pipefail
export MSYS_NO_PATHCONV=1 # Git Bash on Windows

cd "$(dirname "$0")/.."
source=$(pwd)
id="session-test-$$"
tmp=$(mktemp -d)
native() { if command -v cygpath >/dev/null; then cygpath -m "$1"; else echo "$1"; fi; }

cleanup() {
  docker rm --force --volumes "$id-moto" "$id-k3s" >/dev/null 2>&1 || true
  rm -rf "$tmp"
}
trap cleanup EXIT

failures=0
check() { # <label> <expected> <actual>
  if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: expected '$2', got '$3'"; failures=$((failures + 1)); fi
}
contains() { # <label> <text> <file>
  if grep -qF -- "$2" "$3"; then echo "ok    $1"; else echo "FAIL  $1: '$2' not found in:"; tail -15 "$3"; failures=$((failures + 1)); fi
}

# ---- simulated AWS and real Kubernetes
# without its example AMIs, which come with EBS snapshots
docker run -d --name "$id-moto" -e MOTO_EC2_LOAD_DEFAULT_AMIS=false -p 127.0.0.1::5000 motoserver/moto:5.2.6 >/dev/null
docker run -d --name "$id-k3s" --privileged -p 127.0.0.1::6443 "${K3S_IMAGE:-rancher/k3s:v1.36.0-k3s1}" \
  server --disable traefik,metrics-server >/dev/null
port() { docker port "$1" "$2" | head -1 | sed 's/.*://'; }

# the stubs never reach a real account: fixed endpoint, fake keys, no profile
export REAL_AWS REAL_KUBECTL AWS_ENDPOINT_URL AWS_ACCESS_KEY_ID=test AWS_SECRET_ACCESS_KEY=test AWS_REGION=eu-north-1 AWS_PAGER=""
unset AWS_PROFILE AWS_SESSION_TOKEN
REAL_AWS=$(command -v aws) REAL_KUBECTL=$(command -v kubectl)
AWS_ENDPOINT_URL="http://127.0.0.1:$(port "$id-moto" 5000)"
export TEST_DIR=$tmp K3S_CONFIG=$tmp/k3s.yaml

for _ in $(seq 60); do aws sts get-caller-identity >/dev/null 2>&1 && break; sleep 1; done
for _ in $(seq 60); do
  docker exec "$id-k3s" cat /etc/rancher/k3s/k3s.yaml 2>/dev/null |
    sed "s#https://127.0.0.1:6443#https://127.0.0.1:$(port "$id-k3s" 6443)#" >"$K3S_CONFIG" || true
  [ "$(KUBECONFIG=$(native "$K3S_CONFIG") kubectl get nodes -o name 2>/dev/null)" ] && break
  sleep 2
done
k() { KUBECONFIG=$(native "$K3S_CONFIG") "$REAL_KUBECTL" "$@"; }
k wait --for=condition=Ready nodes --all --timeout=2m >/dev/null

# ---- stubs
mkdir -p "$tmp/bin" "$tmp/state"
cat >"$tmp/bin/aws" <<'STUB'
#!/usr/bin/env bash
if [ "$1 $2" = "eks update-kubeconfig" ]; then
  while [ "$1" != --kubeconfig ]; do shift; done
  cp "$K3S_CONFIG" "$2"
else exec "$REAL_AWS" "$@"; fi
STUB
cat >"$tmp/bin/curl" <<'STUB'
#!/usr/bin/env bash
echo "${PUBLIC_ADDRESS:-198.51.100.7}" # the only call is the one that reads the public address
STUB
cat >"$tmp/bin/kubectl" <<'STUB'
#!/usr/bin/env bash
if [ -n "${FAIL_KUBECTL:-}" ] && [[ "$*" == $FAIL_KUBECTL ]]; then echo "simulated kubectl error" >&2; exit 1; fi
# This fixture exercises session cleanup, not ESO installation (covered by Terraform/render tests).
if [[ "$*" == "apply --server-side -k ../gitops/platform/external-secrets" ]] ||
   [[ "$*" == "wait --for=condition=Ready clustersecretstore/aws-secrets-manager --timeout=2m" ]] ||
   [[ "$*" == "wait --for=condition=Established crd/clustersecretstores.external-secrets.io"* ]] ||
   [[ "$*" == "get crd sealedsecrets.bitnami.com"* ]] ||
   [[ "$*" == "-n tiko get secret tiko-secrets"* ]] ||
   [[ "$*" == "apply -f ../gitops/apps/tiko/base/namespace.yaml" ]] ||
   [[ "$*" == "-n tiko apply --server-side -f ../gitops/apps/tiko/overlays/prod/external-secret.yaml" ]] ||
   [[ "$*" == "-n tiko wait --for=condition=Ready externalsecret/tiko-secrets"* ]]; then exit 0; fi
exec "$REAL_KUBECTL" "$@"
STUB
cat >"$tmp/bin/terraform" <<'STUB'
#!/usr/bin/env bash
# creates one simulated AWS resource per root, so that `session.sh check` has something to find
set -euo pipefail
root=${1#-chdir=} action=$2
shift 2
state=$TEST_DIR/state/$root
case $action in
  state)
    if [ "$1" = rm ]; then echo "forget $root $2" >>"$TEST_DIR/calls"; exit; fi
    if [ -f "$state" ]; then echo "some.resource"; fi
    if [ -f "$state" ] && [ "$root" = edge ]; then echo "helm_release.controller"; fi
    if [ -f "$state" ] && [ "$root" = gitops ]; then printf '%s\n' helm_release.applications helm_release.argocd; fi
    exit ;;
  output) if [ "$2" = node_security_group_id ]; then echo sg-nodes; else echo tiko; fi; exit ;;
esac
echo "$action $root $*" >>"$TEST_DIR/calls"
if [ "$action $root" = "${FAIL_TERRAFORM:-}" ]; then echo "simulated terraform error" >&2; exit 1; fi
aws() { "$REAL_AWS" "$@" --output text | tr -d '\r'; }
case "$action $root" in
  "apply network") [ -f "$state" ] || aws ec2 allocate-address --query AllocationId >"$state" ;;
  "destroy network") aws ec2 release-address --allocation-id "$(cat "$state")" ;;
  "apply platform")
    [ -f "$state" ] || aws eks create-cluster --name tiko --role-arn arn:aws:iam::123456789012:role/eks \
      --resources-vpc-config subnetIds=subnet-1,subnet-2 >"$state" ;;
  "destroy platform")
    aws eks delete-cluster --name tiko >/dev/null
    aws logs create-log-group --log-group-name /aws/eks/tiko/cluster ;; # late logs of EKS
  "apply gitops") touch "$state" ;;
  "apply data")
    [ -f "$state" ] || aws rds create-db-instance --db-instance-identifier tiko --engine postgres \
      --db-instance-class db.t4g.micro --allocated-storage 20 --master-username a --master-user-password 12345678 >"$state" ;;
  "apply edge" | "apply gitops") touch "$state" ;;
  "destroy gitops")
    # what Kubernetes created must already be gone, as well as what only Argo CD or the controller of edge can delete
    KUBECONFIG=$K3S_CONFIG "$REAL_KUBECTL" get services,ingress,pvc,pv,applications.argoproj.io,targetgroupbindings.elbv2.k8s.aws \
      -A --no-headers 2>&1 |
      grep -E 'LoadBalancer|ingress|pvc-|applications.argoproj.io/|targetgroupbinding' >"$TEST_DIR/left-in-cluster" || true ;;
  "destroy data")
    aws rds delete-db-instance --db-instance-identifier tiko --skip-final-snapshot >/dev/null ;;
esac
if [ "$action" = destroy ]; then rm "$state"; fi
STUB
chmod +x "$tmp/bin/"*
K3S_CONFIG=$(native "$K3S_CONFIG")
export K3S_CONFIG PATH="$tmp/bin:$PATH"

# ---- copy of the repository layout, with a short setup job (the real one has its own test)
mkdir -p "$tmp/terraform/"{platform,data,network,gitops,secrets} "$tmp/gitops/platform/db-setup"
cp "$source/session.sh" "$tmp/terraform/"
cp "$source/check-persistent-ownership.py" "$tmp/terraform/"
cp "$source/data/main.tf" "$tmp/terraform/data/"
cp "$source/secrets/main.tf" "$source/secrets/versions.tf" "$tmp/terraform/secrets/"
cat >"$tmp/gitops/platform/db-setup/kustomization.yaml" <<'YAML'
resources: [job.yaml]
YAML
cat >"$tmp/gitops/platform/db-setup/job.yaml" <<'YAML'
apiVersion: v1
kind: Namespace
metadata: { name: db-setup }
---
apiVersion: batch/v1
kind: Job
metadata: { name: db-setup, namespace: db-setup }
spec:
  template:
    spec:
      restartPolicy: Never
      containers: [{ name: job, image: "rancher/mirrored-library-busybox:1.37.0", command: ["true"] }]
YAML
backend() { echo "bucket = \"tiko-tfstate-$1\"" >"$tmp/terraform/backend.hcl"; }
allowed() { echo "api_allowed_cidrs = [\"$1\"]" >"$tmp/terraform/platform/terraform.tfvars"; }
run() { # <arguments of session.sh>: sets $code, output in $tmp/out, Terraform calls in $tmp/calls
  : >"$tmp/calls"
  code=0
  bash "$tmp/terraform/session.sh" "$@" >"$tmp/out" 2>&1 </dev/null || code=$?
}
calls() { awk -v a="$1" '$1 == a { printf "%s%s", sep, $2; sep = " " }' "$tmp/calls"; }

echo "---- refusals: nothing is created"
backend 123456789012
allowed 203.0.113.10/32
run up --yes
check "example address refused" "1 0" "$code $(wc -l <"$tmp/calls" | tr -d ' ')"
contains "example address explained" "example address" "$tmp/out"
allowed 198.51.100.7/32
PUBLIC_ADDRESS=198.51.100.99 run up --yes
check "up with another address refused" "1 0" "$code $(wc -l <"$tmp/calls" | tr -d ' ')"
contains "the new address is given" "Put 198.51.100.99/32 there" "$tmp/out"
run up
check "no confirmation, nothing done" "1 0" "$code $(wc -l <"$tmp/calls" | tr -d ' ')"
backend 999999999999
run up --yes
check "other AWS account refused" "1 0" "$code $(wc -l <"$tmp/calls" | tr -d ' ')"
backend 123456789012
run check
check "check passes on an empty account" 0 "$code"
aws secretsmanager create-secret --name tiko/production/application \
  --tags Key=project,Value=tiko Key=lifecycle,Value=persistent >/dev/null
# Synthetic fixture content, never real application credentials.
aws secretsmanager put-secret-value --secret-id tiko/production/application --secret-string fixture-only >/dev/null
aws secretsmanager create-secret --name tiko/production/ses --secret-string fixture-only \
  --tags Key=project,Value=tiko Key=lifecycle,Value=persistent >/dev/null
run check
check "persistent secret is reported but is not a temporary leftover" 0 "$code"
contains "persistent cost remains visible" "KEPT    persistent secrets (still billed): tiko/production/application" "$tmp/out"
aws ecr create-repository --repository-name tiko/frontend >/dev/null # permanent, created by bootstrap
run check
check "image repositories of bootstrap are not a temporary leftover" 0 "$code"
contains "image cost remains visible" "KEPT    image repositories of bootstrap (still billed): tiko/frontend" "$tmp/out"

echo "---- up"
run up --yes
check "up succeeds" 0 "$code"
check "everything is downloaded first" "init init init init init init apply apply apply apply" "$(awk '{printf "%s%s", sep, $1; sep=" "}' "$tmp/calls")"
check "creation order" "network platform data gitops" "$(calls apply)"
contains "no certificate: edge is left out" "edge skipped: the certificate of maw3id.lat is not issued yet" "$tmp/out"
contains "data receives the cluster" "-var eks_cluster_name=tiko -var eks_node_security_group_id=sg-nodes" "$tmp/calls"
check "setup job done" 1 "$(k -n db-setup get job db-setup -o jsonpath='{.status.succeeded}')"
key=$(native "$tmp/key.pem") cert=$(native "$tmp/cert.pem")
openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=maw3id.lat" -keyout "$key" -out "$cert" 2>/dev/null
"$REAL_AWS" acm import-certificate --certificate "fileb://$cert" --private-key "fileb://$key" >/dev/null
run up --yes
check "up can be run again, with edge before Argo CD" "0 network platform data edge gitops" "$code $(calls apply)"
run check
check "check fails during a session" 1 "$code"
contains "check sees the cluster" "BILLED  EKS clusters: tiko" "$tmp/out"
contains "check sees the database" "BILLED  RDS instances: tiko" "$tmp/out"
contains "check sees the address" "BILLED  Elastic IPs: " "$tmp/out"

echo "---- down"
k apply -f - >/dev/null <<'YAML'
apiVersion: apiextensions.k8s.io/v1
kind: CustomResourceDefinition
metadata: { name: applications.argoproj.io }
spec:
  group: argoproj.io
  scope: Namespaced
  names: { kind: Application, plural: applications, singular: application }
  versions:
    - { name: v1alpha1, served: true, storage: true, schema: { openAPIV3Schema: { type: object, x-kubernetes-preserve-unknown-fields: true } } }
---
apiVersion: apiextensions.k8s.io/v1
kind: CustomResourceDefinition
metadata: { name: targetgroupbindings.elbv2.k8s.aws }
spec:
  group: elbv2.k8s.aws
  scope: Namespaced
  names: { kind: TargetGroupBinding, plural: targetgroupbindings, singular: targetgroupbinding }
  versions:
    - { name: v1beta1, served: true, storage: true, schema: { openAPIV3Schema: { type: object, x-kubernetes-preserve-unknown-fields: true } } }
---
apiVersion: v1
kind: Namespace
metadata: { name: tiko }
---
apiVersion: v1
kind: Service
metadata: { name: front, namespace: tiko }
spec: { type: LoadBalancer, ports: [{ port: 8099 }], selector: { app: queue } }
---
apiVersion: networking.k8s.io/v1
kind: Ingress
metadata: { name: front, namespace: tiko }
spec: { defaultBackend: { service: { name: front, port: { number: 8099 } } } }
---
apiVersion: apps/v1
kind: StatefulSet
metadata: { name: queue, namespace: tiko }
spec:
  serviceName: front
  selector: { matchLabels: { app: queue } }
  template:
    metadata: { labels: { app: queue } }
    spec:
      terminationGracePeriodSeconds: 1
      containers:
        - name: queue
          image: rancher/mirrored-library-busybox:1.37.0
          command: ["sleep", "3600"]
          volumeMounts: [{ name: data, mountPath: /data }]
  volumeClaimTemplates:
    - metadata: { name: data }
      spec: { accessModes: [ReadWriteOnce], resources: { requests: { storage: 1Mi } } }
YAML
k wait --for=condition=Established crd/applications.argoproj.io crd/targetgroupbindings.elbv2.k8s.aws --timeout=1m >/dev/null
k apply -f - >/dev/null <<'YAML'
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata: { name: tiko, namespace: default }
---
apiVersion: elbv2.k8s.aws/v1beta1
kind: TargetGroupBinding
metadata: { name: frontend, namespace: tiko }
YAML
k -n tiko rollout status statefulset/queue --timeout=3m >/dev/null
check "a volume is in use before down" 1 "$(k get pv -o name | wc -l | tr -d ' ')"

run down
check "down needs a confirmation" "1 0" "$code $(wc -l <"$tmp/calls" | tr -d ' ')"
PUBLIC_ADDRESS=198.51.100.99 run down --yes
check "address changed: nothing is destroyed" "1 " "$code $(calls destroy)"
contains "address changed: the way out is given" "platform apply, then down again" "$tmp/out"
allowed 198.51.0.0/16
PUBLIC_ADDRESS=198.51.100.99 FAIL_KUBECTL="get nodes*" run down --yes
contains "larger block: the cluster decides" "does not answer" "$tmp/out"
allowed 198.51.100.7/32
FAIL_KUBECTL="delete ingress*" run down --yes
check "cleanup error: nothing is destroyed" "1 " "$code $(calls destroy)"
contains "cleanup error: the cost is recalled" "still billed" "$tmp/out"
FAIL_TERRAFORM="destroy platform" run down --yes
check "destroy error: the network is kept" "1 gitops edge data platform" "$code $(calls destroy)"
check "nothing left in the cluster before the first destroy" "" "$(cat "$tmp/left-in-cluster")"
run down --yes
check "down finishes the work" "0 platform network" "$code $(calls destroy)"
contains "down ends with the check" "No temporary resources remain" "$tmp/out"
contains "persistent secret survived down" "tiko/production/application" "$tmp/out"
contains "late EKS logs deleted" "ok      EKS logs" "$tmp/out"
run down --yes
check "down can be run again" "0 " "$code $(calls destroy)"
run up --yes
SKIP_KUBERNETES=1 run down --yes
check "unreachable cluster: everything is still destroyed" "0 gitops edge data platform network" "$code $(calls destroy)"
contains "unreachable cluster: its controller is forgotten first" "forget edge helm_release.controller" "$tmp/calls"
contains "unreachable cluster: Argo CD is forgotten first" "forget gitops helm_release.argocd" "$tmp/calls"
contains "unreachable cluster: its applications are forgotten too" "forget gitops helm_release.applications" "$tmp/calls"

if [ "$failures" -gt 0 ]; then echo "$failures check(s) failed"; exit 1; fi
echo "All checks passed"
