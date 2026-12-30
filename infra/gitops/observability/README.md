<!-- Story CYBER-632 - owner: Hiba -->
# observability

Cluster observability for Tiko on EKS, deployed by Argo CD (automated sync, prune, selfHeal).

Jira: CYBER-632 (this folder: metrics, logs, traces, alerts, dashboards), CYBER-633 (Falco, Falcosidekick, Wazuh agents: not started)

Status: written, not deployed. Prometheus and Grafana have no placeholder left; Loki, Tempo and Alloy still do.
The services expose metrics; traces are off (`OTEL_SDK_DISABLED: "true"` in the application ConfigMap).

## What runs here (namespace `observability`)

| Component | Chart | Role |
|---|---|---|
| Prometheus, Alertmanager, Grafana, node-exporter, kube-state-metrics, Prometheus Operator | `prometheus-community/kube-prometheus-stack` 94.7.1 | metrics, alerts, dashboards |
| Loki (monolithic) | `grafana-community/loki` 22.0.0 | logs, stored in S3 |
| Tempo (single binary) | `grafana-community/tempo` 3.2.1 | traces, stored in S3 |
| Grafana Alloy (DaemonSet) | `grafana/alloy` 1.16.1 | collects pod logs, receives OTLP from the services |

```text
pods (stdout) ─► /var/log/pods ─► Alloy ─► Loki ─► S3
services ─ OTLP :4317/:4318 ─► Alloy ─► Tempo ─► S3          (traces)
                                    └─► Prometheus OTLP      (metrics, optional)
Prometheus ─ scrape /actuator/prometheus (port "management") ─► 9 services, RabbitMQ
Tempo metrics-generator ─ remote write ─► Prometheus          (service graph)
Grafana ─► Prometheus, Loki, Tempo        Alertmanager ─► receiver "null" (to configure)
```

## Layout

| Path | Content |
|---|---|
| `argocd/` | One Argo CD Application per component. Pick them up from the app-of-apps in `infra/gitops/platform`. |
| `values/` | Helm values, one file per chart |
| `manifests/secrets/` | `SecretStore` of this namespace and `ExternalSecret` for the Grafana admin (wave -1) |
| `manifests/config/` | 10 ServiceMonitors (9 services + RabbitMQ), the `PrometheusRule` with 5 alerts, 10 dashboards (wave 1) |

Sync order (sync waves, effective under an app-of-apps):
`observability-secrets` (-1) → `kube-prometheus-stack` (0, installs the CRDs) → `loki`, `tempo`, `observability-config` (1) → `alloy` (2).
Each Application creates the namespace with Pod Security `enforce: privileged` (node-exporter and Alloy need host access) and `warn/audit: baseline`.

## Access (no Ingress)

Grafana and Alertmanager are not exposed. Use port-forward:

```sh
kubectl -n observability port-forward svc/grafana 3000:80              # http://localhost:3000
kubectl -n observability port-forward svc/kps-alertmanager 9093:9093   # http://localhost:9093
kubectl -n observability port-forward svc/kps-prometheus 9090:9090     # http://localhost:9090
```

Grafana login: the `grafana-admin` Secret, synced by External Secrets from AWS Secrets Manager.

## First installation: Prometheus and Grafana only

Order matters: there is no app-of-apps, so wait for each step before the next one.

1. Merge this folder into the default branch: Argo CD reads `HEAD` on GitHub.
2. Apply the persistent root `infra/terraform/secrets` (reviewed plan: one new container, nothing destroyed).
3. In the AWS console, Secrets Manager > `tiko/observability/grafana-admin`, write the JSON
   `{"username": "...", "password": "..."}`. Never in Git, a tfvars file or a command line.
4. Start the session (`infra/terraform/session.sh up`). On a cluster already running, apply `infra/terraform/platform`
   instead: ESO gets the right to read this secret from `observability-secrets.tf`.
5. Install, from the root of the repository:

```sh
kubectl apply -f infra/gitops/observability/argocd/observability-secrets.yaml
kubectl -n observability wait --for=condition=Ready externalsecret/grafana-admin --timeout=3m
kubectl apply -f infra/gitops/observability/argocd/kube-prometheus-stack.yaml   # wait for Healthy
kubectl apply -f infra/gitops/observability/argocd/observability-config.yaml
```

The Loki and Tempo data sources answer with an error until those two are installed.
The Prometheus volume is deleted with the cluster by `session.sh down`.

## Alerts (`manifests/config/prometheusrule-tiko.yaml`)

| Alert | Fires when |
|---|---|
| `TikoPodCrashLooping` | a container in `tiko` is in CrashLoopBackOff for 5 min |
| `TikoHigh5xxRate` | more than 5 % of a service's requests are 5xx for 5 min |
| `TikoHighLatencyP95` | a service's p95 latency is above 1 s for 10 min |
| `TikoDiskAlmostFull` | a PVC or a node root filesystem has less than 15 % free for 15 min |
| `TikoRabbitMQProblem` | RabbitMQ is down, in memory/disk alarm, or messages wait in `tiko.notification.email.failed` |

Plus the default kube-prometheus-stack rules (nodes, kubelet, workloads).

## Dashboards (Grafana folder "Tiko")

`Tiko / Cluster overview`, and one `Tiko / <service>` per Spring Boot service: requests/s, 5xx, latency
p50/p95/p99, slowest endpoints, JVM heap, GC, CPU, Hikari pool, restarts, logs.
The default kube-prometheus-stack dashboards are also loaded.

## Contract with the apps (`infra/gitops/apps`, services in `backend/`)

Metrics (Services, pods, Spring Boot, RabbitMQ) are done in `infra/gitops/apps/tiko/base`; tracing is not active yet.

| Who | What |
|---|---|
| Each Service in namespace `tiko` | label `app.kubernetes.io/name: <service>` and a port **named `management`** |
| Each pod | same label `app.kubernetes.io/name` (Alloy uses it as the `app` log label) |
| Each Spring Boot service | `micrometer-registry-prometheus`; `management.server.port=<management port>`; `management.endpoints.web.exposure.include=health,prometheus`; `management.metrics.distribution.percentiles-histogram.http.server.requests=true` (p95 alert) |
| Tracing (optional, later) | OTLP export to `http://alloy.observability.svc:4318` (HTTP) or `:4317` (gRPC); JSON logs with `trace_id` / `span_id` fields |
| RabbitMQ | Service `rabbitmq` in `tiko`, label `app.kubernetes.io/name: rabbitmq`, port named `prometheus` (15692) |

Services covered: api-gateway, appointment-service, estimation-service, notification-service, onboarding-service,
organization-service, queue-service, ticket-service, user-service.

## Placeholders to replace (no secret in Git)

`grep -rn REPLACE_ME infra/gitops/observability`

| Placeholder | Where | Comes from |
|---|---|---|
| S3 buckets `REPLACE_ME-loki-*`, `REPLACE_ME-tempo` | `values/loki.yaml`, `values/tempo.yaml` | `infra/terraform` |
| AWS region `REPLACE_ME-aws-region` | same | team decision |
| IRSA role ARNs `arn:aws:iam::REPLACE_ME_ACCOUNT_ID:role/REPLACE_ME-*` | same | `infra/terraform/platform` (IAM roles for pods) |
| `REPLACE_ME-cluster` | `values/alloy.yaml` (log label) | environment name |
| AppProject `default` | `argocd/*.yaml` | `infra/gitops/platform` |
| StorageClass `gp3` | `values/loki.yaml`, `values/tempo.yaml` | not created by the repository: remove the name to use the default class, as Prometheus does |

IAM policy needed per role: `s3:ListBucket` on the bucket, `s3:GetObject`, `s3:PutObject`, `s3:DeleteObject` on its objects.

## Validate locally

```sh
helm template kube-prometheus-stack prometheus-community/kube-prometheus-stack --version 94.7.1 -n observability -f values/kube-prometheus-stack.yaml
kubectl kustomize manifests/config
```
