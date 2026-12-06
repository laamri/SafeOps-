# Flux d'observabilité : logs, métriques, traces, alertes (état au 2026-12-04, 20:45)

Texte seulement, pas de dessin. Ce tableau sert de base pour redessiner le diagramme 1.

Valeurs de la colonne « Où » :
- **cluster** : les deux bouts sont dans le cluster kind `tiko` ;
- **cluster → externe** : sortie vers Internet ;
- **poste → cluster** : depuis le poste de Hiba, par `kubectl port-forward`.

Aucun flux d'observabilité ne passe par les conteneurs Wazuh hors cluster. Les flux vers Wazuh sont dans `flux-siem.md`.

Valeurs de la colonne « Vérifié comment » :
- **passe 20:45** : contrôlé en réel pendant la passe de clôture du 2026-12-04, après le redémarrage de Docker de 19:40 ;
- **mission** : vérifié pendant la mission du 2026-12-03 ou la passe du 2026-12-04 matin, et pas refait depuis ;
- **non vérifié** : rien ne l'a prouvé.

Les ports viennent de `observability/values/*.yaml` et de `kubectl get svc -n monitoring`. Aucun secret, aucune URL de webhook.

## 1. Logs

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| Tous les pods du nœud | alloy-node | stdout/stderr des conteneurs, labels `namespace`, `pod`, `container` | API Kubernetes (HTTPS, via le kubelet) | cluster | passe 20:45 : Loki a reçu des lignes des namespaces `tiko` (2638), `kube-system` (3175), `monitoring` (1522) et `falco` (36) sur 15 min |
| alloy-node | Loki (par `loki-gateway`) | lignes de logs | HTTP:80, `/loki/api/v1/push` | cluster | passe 20:45 : même requête Loki |
| Falcosidekick | Loki (par `loki-gateway`) | événements Falco (labels `rule`, `priority`, `source`) | HTTP:80 | cluster | passe 20:45 : `Loki - POST OK (204)` dans les logs de Falcosidekick ; 44 événements sur 1 h dans Loki (40 Notice, 2 Warning, 1 Critical, 1 Debug du test de chaîne) |
| Événements Kubernetes | Loki | rollout, OOMKilled, FailedScheduling | aucun | cluster | non construit (diff proposé dans `ecarts-et-manques.md`) |

## 2. Métriques

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| node-exporter | alloy-node | métriques du nœud (CPU, mémoire, disque de la VM) | HTTP:9100 (scrape) | cluster | passe 20:45 : `up{job="node-exporter"}` = 1 dans Mimir |
| kubelet (cAdvisor) | alloy-node | métriques des conteneurs (liste filtrée) | HTTPS:10250, `/metrics/cadvisor` (port standard du kubelet) | cluster | passe 20:45 : 105 séries `container_cpu_usage_seconds_total` dans Mimir |
| kube-state-metrics | alloy-cluster | état des pods, déploiements, conteneurs | HTTP:8080 | cluster | passe 20:45 : `up{job="kube-state-metrics"}` = 1 |
| Services annotés `prometheus.io/scrape` (Falcosidekick, CoreDNS) | alloy-cluster | métriques propres de chaque service | HTTP, port de l'annotation ou du port nommé `metrics`/`http` (Falcosidekick : 2801) | cluster | passe 20:45 : `up` = 1 pour `falco/falco-falcosidekick` (2 cibles) et `kube-system/kube-dns` (2 cibles) |
| Logs Keycloak (dans alloy-node) | Mimir | compteur `loki_process_custom_keycloak_events_total` | interne à Alloy, puis remote_write | cluster | mission ; **passe 20:45 : aucune série**, car aucun événement Keycloak depuis le redémarrage d'alloy-node (le compteur ne naît qu'au premier événement) |
| alloy-node, alloy-cluster | Mimir | séries collectées | HTTP:9009, `/api/v1/push` (remote_write) | cluster | passe 20:45 : séries présentes pour tous les jobs ci-dessus |
| Services Java (agent OpenTelemetry) | alloy-cluster | métriques HTTP, JVM, pool JDBC | OTLP gRPC:4317 ou HTTP:4318 | cluster | passe 20:45 : `jvm_memory_used_bytes` présent pour `tiko/api-gateway`, `tiko/appointment-service`, `tiko/platform-service`, `tiko/queue-service` |
| alloy-cluster | Mimir | métriques OTLP converties | HTTP:9009 (remote_write) | cluster | passe 20:45 : même requête |
| Postgres, RabbitMQ, Keycloak (métriques internes) | exporteurs | | aucun | cluster | non construit |
| API server, etcd, scheduler | collecte | métriques du control plane | aucun | cluster | non construit |
| Disque `C:` et `docker_data.vhdx` de l'hôte Windows | collecte | espace libre, taille du disque virtuel | aucun | hôte Windows | non construit. `NodeDiskAlmostFull` ne voit que les systèmes de fichiers de la VM, pas `C:` |

## 3. Traces

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| Services Java (agent injecté par l'OpenTelemetry Operator) | alloy-cluster | spans | OTLP gRPC:4317 / HTTP:4318 | cluster | passe 20:45 : traces dans Tempo (voir ligne suivante) |
| alloy-cluster | Tempo | spans | OTLP gRPC:4317 | cluster | passe 20:45 : recherche Tempo sur 15 min, traces de racine `queue-service` (18), `platform-service` (17), `appointment-service` (15). Aucune trace de racine `api-gateway` dans ces 50 résultats : pas d'appel externe pendant la fenêtre. La propagation gateway → services a été vérifiée pendant la mission |

## 4. Alertes

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| Ruler de Mimir (18 règles d'alerte) | Alertmanager intégré à Mimir | alertes actives | interne au processus `mimir-0` | cluster | passe 20:45 : 18 règles `alerting` chargées (`/prometheus/api/v1/rules`) ; alerte `PodRestartingOften` active pour `tiko/rabbitmq` (`/alertmanager/api/v2/alerts`) |
| Alertmanager (récepteur `discord`) | Discord | messages d'alerte, et message de résolution par défaut | HTTPS:443 (webhook) | cluster → externe | passe 20:45 : `cortex_alertmanager_notifications_total{integration="discord"}` = 9 depuis le démarrage de Mimir à 19:40. **Affichage dans le canal non vérifié** |
| Alertmanager | Discord : message « résolu » | fin d'incident | HTTPS:443 | cluster → externe | **non vérifié** (`send_resolved` absent de la config, donc valeur par défaut `true` d'Alertmanager pour Discord ; aucun message de résolution observé) |
| Falcosidekick | Discord | événements Falco de priorité Warning et plus | HTTPS:443 (webhook) | cluster → externe | passe 20:45 : `Discord - POST OK (204)` à 20:17:22, 20:17:27 et 20:36:19 (voir `flux-siem.md`) |

## 5. Consultation

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| Grafana | Mimir | requêtes PromQL | HTTP:9009, `/prometheus` | cluster | mission (datasources) ; non refait en passe 20:45 |
| Grafana | Loki (par `loki-gateway`) | requêtes LogQL | HTTP:80 | cluster | mission ; non refait |
| Grafana | Tempo | requêtes de traces, liens traces ↔ logs | HTTP:3200 | cluster | mission ; non refait |
| Poste de Hiba | Grafana | tableaux de bord | `kubectl port-forward svc/grafana` → HTTP:80 du Service, port 3000 du pod | poste → cluster | passe 20:45 : `/api/health` → 200, mais **en 8,9 s** ; anonyme `/api/search` → 401. La sonde de disponibilité (délai 1 s) échoue : pod `grafana` à 1/2 |
| Poste de Hiba | Mimir, Alertmanager | API, liens « Source » des messages | `port-forward` → HTTP:9009 | poste → cluster | passe 20:45 (API utilisées pour ce tableau) |
