# Diagramme 1 : observabilité, état réel (mis à jour le 2026-12-04, 20:45)

> **Passe de clôture du 2026-12-04.**
> - Le tableau des flux, avec ports et preuves refaites après le redémarrage de Docker, est dans `flux-observabilite.md`.
> - Constats de cette passe : Grafana répond en 8,9 s à `/api/health` et sa sonde de disponibilité (1 s) échoue, d'où le pod à 1/2 (cause non établie) ; RabbitMQ redémarre en boucle depuis le redémarrage de Docker (`.erlang.cookie: eacces`), d'où l'alerte `PodRestartingOften` active.

À partir de ce document, on redessine le diagramme 1 d'après ce qui tourne vraiment dans le cluster kind `tiko`.

Statuts :
- **vérifié** : observé de bout en bout pendant la mission ;
- **construit non vérifié** : en place, mais rien ne l'a prouvé ;
- **non construit** : absent.

## 1. Composants

| Composant | Où | Rôle | Configuré par |
|---|---|---|---|
| Dépôt Git `observability/` | dépôt | Source de vérité de la stack | `Makefile` (cibles `install`, `otel`, `otel-inject`, `dashboards`), `versions.env` (versions figées), `values/*.yaml`, `charts/mimir/` |
| alloy-node | `monitoring`, DaemonSet (release `alloy-node`, révision 6) | Logs de tous les pods → Loki ; node-exporter et cAdvisor → Mimir ; branche sécurité (événements Keycloak, rejets JWT) → compteur Mimir et syslog Wazuh ; ses propres métriques | `values/alloy-node.yaml` (`alloy.configMap.content`, `stabilityLevel: public-preview`) |
| alloy-cluster | `monitoring`, Deployment (révision 4) | kube-state-metrics → Mimir ; récepteur OTLP 4317/4318 (traces → Tempo, métriques → Mimir) ; collecte de tout Service annoté `prometheus.io/scrape` | `values/alloy-cluster.yaml` |
| kube-state-metrics | `monitoring` | État des objets Kubernetes | chart `prometheus-community/kube-state-metrics`, version dans `versions.env` |
| node-exporter | `monitoring`, DaemonSet | Métriques du nœud (disque, CPU, mémoire) | chart `prometheus-node-exporter` |
| OpenTelemetry Operator + `Instrumentation tiko-java` | `opentelemetry-operator-system` ; CR dans `tiko` | Injecte l'agent Java dans les pods du namespace annoté | `make otel` (`otel/instrumentation.yaml`), `make otel-inject` (annotation du namespace `tiko`) ; exclusions par `inject-java: "false"` dans `k8s-local/apps.yaml` |
| Mimir 3.2.3 (monolithique) | `monitoring`, StatefulSet `mimir-0`, PVC | Stockage des métriques, ruler, Alertmanager intégré | chart local `charts/mimir/` ; règles `charts/mimir/rules/*.yaml` (ConfigMap `mimir-rules`, relue chaque minute) ; config de repli d'Alertmanager dans le Secret `mimir-alertmanager-config` (non lu) |
| Loki 3.7.11 | `monitoring`, PVC | Stockage des logs (pods, Falco) | `values/loki.yaml` ; aucune règle de ruler |
| Tempo 3.1.1 | `monitoring`, PVC | Stockage des traces | `values/tempo.yaml` |
| Grafana 13.3.2 | `monitoring` | Datasources Mimir, Loki, Tempo avec liens logs ↔ traces ; 6 tableaux de bord en code | `values/grafana.yaml` ; tableaux dans `dashboards/*.json`, chargés par `make dashboards` (ConfigMaps étiquetées `grafana_dashboard=1`) ; admin dans le Secret `grafana-admin` |
| Falco 0.45.2 (`modern_ebpf`) + Falcosidekick (2 réplicas) | `falco` | Détection par appels système ; sorties Loki, syslog (Wazuh), Discord (Warning et plus) | `values/falco.yaml` (dont `customRules` : règles et exception Tiko) ; webhook Discord en `existingSecret` (non lu) |
| Discord | externe | Notifications des alertes Mimir et de Falco | récepteur `discord` du Secret `mimir-alertmanager-config` ; sortie Discord de Falcosidekick |
| Application Tiko | `tiko` | 4 services Java (api-gateway, platform-service, queue-service, appointment-service), keycloak, postgres, rabbitmq, frontend | `k8s-local/apps.yaml` |

## 2. Flux

| Source → destination | Protocole / port | Contenu | Statut |
|---|---|---|---|
| Pods (tous namespaces) → alloy-node | API Kubernetes (logs) | stdout/stderr, labels `namespace`, `pod`, `container`, `app` | vérifié |
| alloy-node → Loki | HTTP push `loki-gateway:80` | logs | vérifié |
| node-exporter, cAdvisor → alloy-node → Mimir | scrape HTTP, puis remote_write `mimir:9009` | métriques du nœud et des conteneurs | vérifié |
| kube-state-metrics → alloy-cluster → Mimir | scrape `:8080`, remote_write | état des pods, déploiements, conteneurs | vérifié |
| Services Java (agent OTel) → alloy-cluster | OTLP gRPC/HTTP 4317/4318 | traces, métriques HTTP, JVM, pool JDBC (`job=tiko/<service>`) | vérifié |
| alloy-cluster → Tempo | OTLP gRPC 4317 | traces | vérifié (4 services, propagation gateway → services) |
| alloy-cluster → Mimir | remote_write | métriques OTLP converties | vérifié |
| Services annotés `prometheus.io/scrape` → alloy-cluster → Mimir | scrape HTTP | Falcosidekick (`falcosecurity_falcosidekick_outputs_total`), CoreDNS | vérifié (`up=1`) |
| Logs Keycloak → alloy-node → Mimir | traitement interne, puis remote_write | `loki_process_custom_keycloak_events_total{kc_event, kc_admin_op}` | vérifié (`LOGIN_ERROR`, `LOGIN`, `CODE_TO_TOKEN`) |
| alloy-node → Wazuh | syslog RFC5424, UDP 514 | lignes Keycloak et rejets JWT | vérifié (alertes 100121, 100122, 100130, 100131) |
| Falco → Falcosidekick → Loki | HTTP | événements Falco (labels `rule`, `priority`, `k8s_ns_name`) | vérifié |
| Falcosidekick → Discord | HTTPS webhook | événements Warning et plus | vérifié (compteur `discord ok`) |
| Mimir ruler → Alertmanager (intégré) → Discord | interne, HTTPS webhook | alertes des 18 règles, avec inhibition `PodCrashLooping` → `PodNotReady`, `PodRestartingOften` (même namespace et pod) | vérifié le 2026-12-04 : un pod en crash = 1 seul message (compteur `cortex_alertmanager_notifications_total`) ; message « résolu » non vérifié |
| Grafana → Mimir, Loki, Tempo | HTTP | requêtes ; liens trace_id ↔ logs | vérifié |
| Équipe → Grafana | `kubectl port-forward svc/grafana` | consultation, authentifiée (anonyme : 401) | vérifié |
| API server, etcd, kubelet → collecte | aucun | métriques et audit du control plane | non construit |
| Événements Kubernetes → Loki | aucun | événements (rollout, OOM, échec de planification) | non construit (diff proposé dans `ecarts-et-manques.md`) |
| Postgres, RabbitMQ, Keycloak → exporteurs | aucun | métriques internes des bases et du broker | non construit (seulement la disponibilité par kube-state-metrics et le pool JDBC vu des services) |

## 3. Écarts avec le diagramme d'origine

| Écart | Type |
|---|---|
| Alloy est scindé en deux releases : `alloy-node` (DaemonSet) et `alloy-cluster` (Deployment). Le diagramme n'en montre qu'un | déplacé |
| Alertmanager séparé → intégré à Mimir (`/alertmanager`) | déplacé |
| ServiceMonitor / PodMonitor → annotation `prometheus.io/scrape` lue par alloy-cluster (pas de CRD Prometheus Operator) | renommé |
| `/metrics*` des services Java → métriques de l'agent OpenTelemetry en OTLP (aucun service n'expose `/actuator/prometheus`) | renommé |
| `profile-notification` → `platform-service` | renommé |
| Branche sécurité d'alloy-node (Keycloak, JWT) vers Mimir et Wazuh | ajouté |
| OpenTelemetry Operator (injection par annotation de namespace) | ajouté |
| Tableaux de bord : `securite-soc`, `services-red`, `sante-stack`, `plateforme-vue-ensemble`, `tiko-pods`, `falco-alerts` | ajouté |
| Collecte du control plane, événements Kubernetes, postgres-exporter, métriques Keycloak et RabbitMQ | absent (dans le diagramme, non construit) |
| Ruler Loki | absent (remplacé par des métriques dérivées dans Alloy, évaluées par Mimir) |
| Agent Wazuh en DaemonSet | absent (demande la clé d'enrôlement, dans `wazuh-docker/`) |
| CI/CD qui déploie la stack | absent (le `Makefile` est lancé à la main) |
| NetworkPolicy | absent |

## 4. Où chaque élément est configuré

- **Collecte des logs** : `values/alloy-node.yaml`, bloc `loki.source.kubernetes "pods"`. Tous les pods du nœud sont lus, sans liste.
- **Branche sécurité** : `values/alloy-node.yaml`, blocs `loki.process "security"`, `otelcol.processor.transform "wazuh"` et `otelcol.exporter.syslog "wazuh"`. Le filtre porte sur des motifs de log, pas sur des noms de service.
- **Métriques du nœud et des conteneurs** : `values/alloy-node.yaml`, scrapes `node_exporter` et `cadvisor`, avec une liste de métriques gardées.
- **Collecte par annotation** : `values/alloy-cluster.yaml`, `discovery.kubernetes "annotated_services"`. Un nouvel exporteur annoté est collecté sans modifier le fichier.
- **OTLP** : `values/alloy-cluster.yaml`, `otelcol.receiver.otlp`. L'agent est injecté par l'annotation du namespace (`make otel-inject`).
- **Alertes** : `charts/mimir/rules/kubernetes.yaml` (7 règles : pods dont `PodCrashLooping`, qui reconnaît aussi 3 redémarrages en 5 min sur un conteneur non prêt pour devancer les alertes qu'il inhibe, déploiements, disque, stack) et `services-et-securite.yaml` (11 règles : RED, stockage, sécurité, chaîne SIEM). Elles sont définies par namespace, `job`, technologie d'image ou label.
- **Notifications** : Secret `monitoring/mimir-alertmanager-config`, clé `fallback.yaml` (récepteur Discord, non lu), ruler `poll_interval: 1m` dans `charts/mimir/templates/configmap.yaml`. Routage réel : un seul récepteur, aucune sous-route, `group_by: [alertname, namespace]`, `group_wait: 30s`, `group_interval: 5m`, `repeat_interval: 4h`. `send_resolved` n'est **pas écrit** dans `fallback.yaml` (relu le 2026-12-04 à 20:30, clés seulement) et aucune config propre au tenant n'existe (`/api/v1/alerts` → `alertmanager_config: ""`). C'est donc la valeur par défaut d'Alertmanager pour `discord_configs` qui s'applique : `true` (documentation d'Alertmanager ; non vérifié en réel, aucun message « résolu » observé).
- **Inhibition** : source de vérité `charts/mimir/alertmanager/inhibit-rules.yaml`, fusionnée dans le Secret par `scripts/alertmanager-inhibit.sh --apply` (le Secret est lu en mémoire, jamais affiché), puis redémarrage de `mimir-0`.
- **URL externes** : `alertmanager.external_url` (`http://localhost:19009/alertmanager`) et `ruler.external_url` (`http://localhost:13000`, Grafana) dans `charts/mimir/templates/configmap.yaml`. Valables seulement avec les port-forwards ; le lien « Source » des messages pointe vers `/graph`, absent de Grafana (URL publique et gabarit Discord à décider).
- **Tableaux de bord** : `dashboards/*.json`, cible `make dashboards`. Les variables `namespace` et `job` sont des motifs ; les sélecteurs Loki ont toujours un matcher non vide.
- **Liens logs ↔ traces** : `values/grafana.yaml`, `derivedFields` de Loki (trace_id du motif `[trace,span]`) et `tracesToLogsV2` de Tempo.
