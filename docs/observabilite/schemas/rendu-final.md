# Rendu final : source de vérité des 3 schémas Miro (observabilité, SIEM, CI/CD)

Chaque boîte et chaque flèche d'un schéma doit correspondre à une ligne de ce fichier. Ce qui n'y figure pas n'existe pas, ou n'a pas été vérifié.

**Contrôles faits le 2026-12-06, de 13:37 à 13:42 UTC ; lignes mises à jour après le lot T1-T6 du même jour (13:53-14:09 UTC, détail dans `journal-claude-code.md`).** Ils passent par `kubectl`, `helm`, `docker`, l'API Grafana (sources Mimir, Loki, Tempo), l'API de Mimir, les commandes du manager et de l'indexer Wazuh, l'API publique de GitHub et la lecture des fichiers du dépôt. Les preuves plus anciennes viennent de tests réels consignés dans `journal-claude-code.md` ; elles sont datées. Aucune valeur de secret n'est reproduite.

**Statuts.**
- **construit et testé** : en place, et vu fonctionner (date et preuve).
- **construit non testé** : en place (cluster ou fichier), mais jamais vu fonctionner.
- **non construit** : absent.

Pour la CI/CD, « exécuté et observé » correspond à *construit et testé*, et « écrit » à *construit non testé*.

La version précédente du fichier (12-05, autre structure, avec les écarts avec le board Miro) est sauvegardée hors du dépôt : `scratchpad/backups/jira/rendu-final.avant-12-06.md`.

---

## 1. Observabilité (LGTM)

**Kubernetes : v1.37.0** (serveur ; `kubectl version` à 13:37:49, client v1.34.1).
- Cluster kind `tiko`, un seul nœud `tiko-control-plane` (Debian 13, containerd 2.3.4).
- CNI **kindnet** (`kindest/kindnetd:v20260820-69b56db7`), pas Calico.
- Namespaces : `monitoring`, `falco`, `opentelemetry-operator-system`, `tiko`.

### Composants

| Élément | Rôle | Statut | Preuve |
|---|---|---|---|
| alloy-node (DaemonSet, Helm rév. 6, Alloy v1.22.0) | Logs de tous les pods, scrape node-exporter et cAdvisor, branche sécurité vers Wazuh | construit et testé | Loki, 15 min à 13:38 : `kube-system`=191, `monitoring`=1576, `tiko`=135 lignes ; `up{job="alloy-node"}`=1 |
| alloy-cluster (Deployment, Helm rév. 4) | kube-state-metrics, récepteur OTLP 4317/4318, scrape par annotation `prometheus.io/scrape` | construit et testé | `up` = 1 pour kube-state-metrics, falcosidekick ×2, kube-dns ×2 (13:38) ; séries OTLP de 4 jobs `tiko/*` |
| kube-state-metrics 2.20.0 (Helm rév. 2) | État des objets Kubernetes | construit et testé | `count(kube_pod_info)` = 30 (13:38) |
| node-exporter 1.13.1 (Helm rév. 2) | Métriques du nœud | construit et testé | `count(node_cpu_seconds_total)` = 96 (13:38) |
| kubelet / cAdvisor | Métriques CPU et mémoire des conteneurs | construit et testé | `count(container_cpu_usage_seconds_total{namespace="tiko"})` = 24 (13:38) |
| Mimir 3.2.3 monolithique (Helm rév. 10) | Stockage des métriques, API PromQL | construit et testé | source Grafana « Mimir » : OK (13:38) ; `up` : 7 cibles, toutes à 1 |
| Mimir ruler | Évalue les règles d'alerte | construit et testé | `/api/v1/rules` (13:38) : 7 groupes, 19 alertes, toutes `health=ok` ; aucune active |
| Règles d'alerte, révision 10 (`DeploymentWithoutReplica`, groupe `kubernetes-workloads`) | Service sans aucun pod disponible depuis 1 min | construit et testé | 12-05 : `frontend` mis à 0 à 20:32:39 → envoi Discord à 20:37:01, « résolu » à 20:41:51 |
| Alertmanager (intégré à Mimir) | Regroupe, inhibe, notifie | construit et testé | `/alertmanager/api/v2/status` (13:39) : un récepteur `discord`, inhibition présente, `repeat_interval` 4h ; 2 envois et 0 échec le 12-05 (test ci-dessus) |
| Loki 3.7.11 (Helm rév. 2) | Stockage des logs | construit et testé | source « Loki » : OK (13:38) ; lignes par namespace ci-dessus |
| Tempo 3.1.1 (Helm rév. 2) | Stockage des traces | construit et testé | source « Tempo » : OK ; 200 traces en 1 h (13:38), racines queue-service 73, appointment-service 72, platform-service 53, api-gateway 2 |
| Grafana 13.3.2 (Helm rév. 4) + sidecar de tableaux | Visualisation ; charge les ConfigMaps `grafana_dashboard=1` | construit et testé | 3 sources OK (13:38) ; sidecar a écrit `sante-smartqueue.json` le 12-06 à 11:31:33 |
| Tableau `services-red` | Trafic, 5xx, durées, JVM, stockage | construit et testé | ConfigMap présente (13:38) ; requêtes contrôlées le 12-03 (journal) |
| Tableau `securite-soc` | Vue d'ensemble CYBER-605 en haut (état Falco vert, orange ou rouge ; encart Kyverno ; pipeline) ; Falco par règle, par pod, règles × pods ; Keycloak ; 401/403 ; santé de la chaîne | construit et testé | 12-06 16:20:44 : ConfigMap rechargée par le sidecar ; 16:21:13 : API 200, version 5, 16 panneaux (21 avec les lignes), toutes les requêtes OK. Test réel : `kubectl exec -it` dans le pod jetable `cyber605-exec-test` (16:21:31, Wazuh 100100), daté de 14:31 à cause du décalage de Falco (incertitude 16). Test rejoué après redémarrage de Falco : pod jetable `cyber605-exec-test2`, 16:41:55 (Falco et Wazuh 100100) ; visible sur « 15 dernières minutes » dans « Événements Falco par pod » et « Règles × pods » (16:42:55). Revérifié 16:41:37 : ConfigMap identique au fichier du dépôt, API 200, 16 panneaux |
| Panneau « Pipeline : saisie manuelle, non alimenté automatiquement » (`securite-soc`) | Chiffres CI recopiés de la section 3 | construit et testé (saisie manuelle) | 12-06 16:20 : texte affiché par l'API ; aucune requête, aucun appel vers GitHub ; chiffres lus le 12-06 à 13:40, à ressaisir à la main |
| Tableau `sante-smartqueue` | req/s, 5xx, p95, CPU et mémoire par pod | construit et testé | 12-06 12:28:01, sous charge k6 (30 req/s) : 42 req/s, 0 % de 5xx, p95 0,030 s |
| Tableaux `falco-alerts`, `plateforme-vue-ensemble`, `sante-stack`, `tiko-pods` | Vues historiques | construit non testé | ConfigMaps présentes (13:38) ; non recontrôlés depuis le 12-03 |
| OpenTelemetry Operator 0.162.0 (chart 0.129.3, rév. 2) | Injecte l'agent Java | construit et testé | pod Running (13:38) ; `Instrumentation tiko-java` → `http://alloy-cluster.monitoring.svc.cluster.local:4318` |
| Injection de l'agent Java (annotation du namespace `tiko`) | Traces et métriques HTTP et JVM sans toucher au code | construit et testé | init-conteneur `opentelemetry-auto-instrumentation-java` sur les 4 services Java ; traces des 4 dans Tempo (13:38) |
| RabbitMQ : logs | Broker de messages ; ses logs vont dans Loki | construit et testé | Loki : 206 lignes du pod `rabbitmq-7898d69545-…` sur 24 h (13:41) |
| RabbitMQ : alertes `DataStoreNotReady` / `DataStoreMissing` (par motif d'image) | Broker absent ou non prêt | construit non testé | règles présentes et `ok` dans le ruler (13:38) ; jamais déclenchées |
| RabbitMQ : traces des messages | Spans producteur et consommateur | construit non testé | 0 span `messaging.system=rabbitmq` dans Tempo sur 24 h (13:38) |
| RabbitMQ : métriques | Files, messages, connexions | construit et testé | 12-06 : Service `rabbitmq` annoté (port 15692 du plugin `rabbitmq_prometheus`), `k8s-local/apps.yaml` ; 13:54:58 : `up{job="tiko/rabbitmq"} = 1`, 220 séries `rabbitmq_*` |
| Métriques Keycloak (`/metrics`, port de management 9000) | Identité | construit et testé | 12-06 : `KC_METRICS_ENABLED=true` et Service annoté (port 9000), `k8s-local/apps.yaml` ; 13:57:57 : `up{job="tiko/keycloak"} = 1`, 940 séries dont 62 `jvm_*` |
| Métriques Postgres (postgres-exporter v0.21.1) | Bases | construit et testé | 12-06 : `observability/exporters/postgres-exporter.yaml` (`make exporters`), identifiants du Secret existant `tiko-env` (superutilisateur) ; 14:00:35 : `pg_up = 1`, 617 séries `pg_*` |
| Ruler Loki, événements Kubernetes vers Loki, métriques du control plane | Alertes sur logs, rollouts, API server | non construit | absents des values ; aucun groupe de règles Loki |
| NetworkPolicy de quarantaine (`quarantine=true`, namespace `tiko`) | Isoler un pod (entrée et sortie) | construit et testé | 12-06 : kindnet applique les NetworkPolicy (test de refus 14:04:25) ; `observability/security/quarantine-networkpolicy.yaml` (`make quarantine`) ; 14:06:08 : pod jetable étiqueté → entrée, sortie et DNS coupés ; 14:06:43 : label retiré → rétabli |
| NetworkPolicy de flux (qui parle à qui) | Limiter les flux en temps normal | non construit | seule la politique `quarantine` existe (12-06 14:07) |

### Flux

| Élément | Rôle | Statut | Preuve |
|---|---|---|---|
| Logs : pods → alloy-node → Loki (HTTP:80, `loki-gateway`) | stdout et stderr de tous les pods | construit et testé | comptes Loki par namespace (13:38) |
| Métriques : node-exporter (9100) et cAdvisor (10250) → alloy-node → Mimir (remote_write HTTP:9009) | Nœud et conteneurs | construit et testé | séries `node_cpu` et `container_cpu` (13:38) |
| Métriques : kube-state-metrics (8080) et services annotés → alloy-cluster → Mimir | État des objets, Falcosidekick, CoreDNS | construit et testé | `up` = 1 pour ces jobs (13:38) |
| Métriques : agents Java → alloy-cluster (OTLP 4317/4318) → Mimir | HTTP et JVM des 4 services | construit et testé | `http_server_request_duration_seconds` et `jvm_memory_used_bytes` : 4 jobs (13:38) |
| Traces : agents Java → alloy-cluster (OTLP) → Tempo (OTLP 4317) | Traces distribuées gateway → services | construit et testé | 200 traces en 1 h (13:38) |
| Événements Falco : Falcosidekick → Loki | Pour les tableaux de sécurité | construit et testé | `falcosecurity_falcosidekick_outputs_total` sur 24 h : loki/ok = 39 (13:41) |
| Requêtes : Grafana → Mimir, Loki, Tempo | PromQL, LogQL, TraceQL | construit et testé | santé des 3 sources (13:38) |
| Alertes : ruler Mimir → Alertmanager → Discord (HTTPS:443, webhook en Secret) | Notification d'équipe | construit et testé | 12-05 20:37:01 (alerte) et 20:41:51 (« résolu ») ; affichage dans le salon non vérifié |

---

## 2. SIEM (Wazuh)

### Composants

| Élément | Rôle | Statut | Preuve |
|---|---|---|---|
| Falco 0.45.2 (chart 9.2.2, Helm rév. 8, `modern_ebpf`) | Détection sur les appels système, sur tout le noyau de la VM Docker Desktop | construit et testé | 12-06 11:13:40 : `falco_rules.yaml`, `tiko-exceptions.yaml`, `tiko-rules.yaml` « schema validation: ok » ; 35 événements dans Loki sur 24 h (13:38) |
| Règles Falco Tiko (`values/falco.yaml`) | Pod privilégié, écriture de fichier sensible, lecture de `/etc/shadow` ou `/etc/gshadow` ; exceptions (démons Wazuh, bruit Docker Desktop) | construit et testé | 12-06 11:20:33 : lecture de shadow → règle Tiko ×1, règle par défaut ×0 ; 12-04 : pod privilégié et écriture réels ; 12-05 19:46 : cas positif du filtre |
| Falcosidekick 2.35.1 (2 réplicas) | Distribue les événements : Loki, syslog (Wazuh), Discord (Warning et plus) | construit et testé | 24 h (13:41) : syslog/ok 39, loki/ok 39, discord/ok 7 ; aucune série en erreur |
| Transport syslog UDP 514 (Falcosidekick → manager 172.20.0.3, réseau Docker `kind`) | Événements Falco en JSON | construit et testé | socket UDP 514 ouverte dans le manager (13:39) ; alerte 100116 reçue le 12-06 à 11:20:34 |
| Raccordement du manager au réseau `kind` | Rend le manager joignable depuis le cluster | construit et testé | `docker network inspect kind` (13:39) : `tiko-control-plane` 172.20.0.2, manager 172.20.0.3 ; fait à la main, vérifié par `scripts/wazuh-kind-network.sh` |
| Branche sécurité d'alloy-node (Keycloak et rejets JWT → syslog RFC5424 UDP 514) | Logs d'authentification vers Wazuh | construit et testé | de bout en bout le 12-03, 17:14-17:34 (100121, 100122, 100123, 100130, 100131) ; non refait depuis |
| Wazuh manager 4.14.11 (Docker Compose, hors cluster) | Décode, corrèle, note les alertes | construit et testé | `wazuh-control status` (13:39) : analysisd, remoted, logcollector, db, execd, apid en marche ; 8480 règles chargées |
| Règles locales `siem/local_rules.xml` (23 règles, 100100 à 100131) et décodeurs `siem/local_decoder.xml` (13) | Détection Tiko par motif, MITRE | construit et testé | `wazuh-deploy-rules.sh --dry-run` (13:39) : identiques au manager ; niveaux ci-dessous |
| Script `observability/scripts/wazuh-deploy-rules.sh` | Déploiement idempotent, sauvegarde, validation, retour arrière | construit et testé | 12-06 11:14-11:20 : vraie copie, `--rollback` puis redéploiement (8479 → 8480 règles) |
| Wazuh indexer 4.14.11 | Stocke les alertes (`wazuh-alerts-*`) | construit et testé | `_count` (13:39) : 17 alertes du 12-06, autant que `alerts.json` du manager (17) ; 12 règles locales des deux côtés ; 100116 indexée |
| Wazuh dashboard 4.14.11 | Recherche, vues MITRE | construit non testé | conteneur Up ; `https://127.0.0.1:8443/app/login` → 200 (13:39) ; aucune connexion faite |
| Script `observability/scripts/siem-chain-check.sh` | Santé de la chaîne Falco → Wazuh, sans Discord | construit et testé | 12-04 20:35:38 « chaîne SIEM OK » (journal) |
| Alertes Mimir du groupe `security-chain` (4) | Sortie Falcosidekick en échec, export syslog en échec, composant absent | construit non testé | présentes et `ok` (13:38) ; jamais déclenchées |

**Constat (mis à jour le 12-06, 14:03).** Rule 100106 (level 12) was raised by false positives from RabbitMQ's health check since 12-03: `rabbitmq-diagnostics` made Falco fire « Redirect STDOUT/STDIN to Network Connection in Container ». A narrow Falco exception is now deployed (revision 9, `tiko_rabbitmq_diagnostics_probe`: container `rabbitmq`, process `erl_child_setup`, great-grandparent `rabbitmq-diagnostics`). Test: 10 runs, 0 events; a real redirect (`nc … -e`) in `rabbitmq` and `postgres` is still detected and reaches Wazuh 100106. A few older events came from `rabbitmqctl` or `beam.smp` ancestors; they are not covered.

### Niveaux réels des règles locales (lus dans `siem/local_rules.xml`, 13:39)

| Règle | Cas d'usage | Niveau | MITRE | Déclencheur | Testé en réel |
|---|---|---|---|---|---|
| 100101 | base Falco | 3 | — | tout événement décodé `falco` | oui (chaque événement) |
| 100113 | santé de la chaîne | 3 | — | `SIEM chain health check` ou `Test rule` | oui, 12-04 |
| 100100 | UC2 | 12 | T1059 | `Terminal shell in container` | oui, 12-06 14:07:41 (`kubectl exec -it` dans `frontend`) |
| 100102 | UC2 | 12 | T1059, T1105 | shell non sûr, binaire déposé, exécution en mémoire | oui, 12-05 19:46 (`Drop and execute`) |
| 100103 | UC6 | 12 | T1003.008 | `Read sensitive file untrusted` et apparentées | oui, 12-05 20:28 |
| 100116 | UC6 | 12 | T1003.008 | règle Tiko `Read shadow file in workload container` | oui, 12-06 14:07:47 (pod jetable `busybox`) |
| 100104 | UC6 | 10 | T1552.001 | recherche de clés ou d'identifiants | non (`wazuh-logtest` seulement) |
| 100105 | UC8 | 10 | T1613 | `Contact K8S API Server From Container` | non (`wazuh-logtest` seulement) |
| 100106 | UC8 | 12 | T1059.004, T1095 | netcat, redirection vers le réseau, socket brute | oui, 12-06 14:03:33 (`nc … -e` dans `rabbitmq` et `postgres`) ; faux positifs RabbitMQ supprimés |
| 100107 | UC8 | 12 | T1070.002 | `Clear Log Activities` | oui, 12-05 19:46 |
| 100108 | UC5 (sans FIM) | 10 | T1222.002 | lien sur un fichier sensible | oui, 12-03 |
| 100109 | UC5 (sans FIM) | 12 | T1485 | `Remove Bulk Data from Disk` | oui, 12-03 |
| 100115 | UC5 (sans FIM) | 12 | T1098, T1565.001 | règle Tiko `Write to sensitive file in workload container` | oui, 12-04 |
| 100110 | UC4 | **14** | T1611 | évasion d'un conteneur privilégié (debugfs, release_agent, module noyau) | oui, 12-03 (Debugfs) |
| 100111 | UC4 | 10 | T1055.008 | `PTRACE attached to process`, anti-debug | oui, 12-04 |
| 100114 | UC4 | 12 | T1610, T1611 | règle Tiko `Privileged container started in workload namespace` | oui, 12-04 |
| 100112 | générique Falco | 10 | — | toute autre règle de priorité Error et plus | non (`wazuh-logtest` seulement) |
| 100120 | base Keycloak | 0 | — | toute ligne décodée `keycloak-events` | oui (base de 100121 et 100123) |
| 100121 | UC1 | 5 | T1110 | `LOGIN_ERROR` | oui, 12-03 |
| 100122 | UC1 | 10 | T1110.001 | 5 échecs en 60 s depuis la même IP | oui, 12-03 |
| 100123 | UC7 | 8 | T1098 | action d'administration Keycloak | oui, 12-03 |
| 100130 | UC3 | 3 | — | rejet par le filtre JWT (401) | oui, 12-03 |
| 100131 | UC3 | 8 | T1110, T1190 | plus de 20 rejets en 5 min | oui, 12-03 |

### Non construit

| Élément | Rôle | Statut | Preuve |
|---|---|---|---|
| Agent Wazuh 4.14.11 (DaemonSet `wazuh-agent`, namespace `wazuh-agent`) : enrôlement et connexion au manager | Agent par nœud, relié à 172.20.0.3 (1515 enrôlement, 1514 événements) | construit et testé | 12-06 : `observability/security/wazuh-agent.yaml` (`make wazuh-agent`), appliqué à 16:29:46 ; clé reçue 16:30:04 ; `agent_control -l` 16:31:37 : `001 k8s-tiko-control-plane, Active` ; 1 472 messages envoyés, tampon vide (16:32) |
| FIM du nœud (`/etc`, `/usr/bin`, `/usr/sbin`, temps réel, lecture seule) | Intégrité des fichiers | construit et testé | 12-06 : fichier jetable créé puis supprimé dans `/etc` du nœud → règle 554 (16:31:49) et 553 (16:31:59), agent 001, présentes dans `alerts.json` **et dans l'indexer** (2 résultats) |
| Collecte des logs des pods par l'agent (`/var/log/pods`, sauf ses propres logs) | Logs des conteneurs vers Wazuh | construit non testé | 12-06 : 148 fichiers suivis, exclusion de ses propres logs confirmée (« File excluded ») ; aucune alerte issue de ces logs à ce jour (aucune règle ne les décode encore) |
| SCA, inventaire (syscollector), rootcheck | Conformité, inventaire | non construit | désactivés dans l'`ossec.conf` de l'agent (hors périmètre de CYBER-607) |
| Active Response | Blocage, arrêt de processus | non construit | un agent existe depuis le 12-06, mais l'Active Response y est désactivée (`<active-response><disabled>yes</disabled>`), comme demandé |
| Webhook Alertmanager → Wazuh | Alertes Mimir dans le SIEM | non construit | Alertmanager (13:39) : seule intégration `discord` |
| Wazuh → Discord ou Jira | Notification et ticket depuis Wazuh | non construit | `wazuh-integratord not running` (13:39) |
| Falcosidekick → Alertmanager | Événements Falco dans Alertmanager | non construit | choix documenté le 12-06 (`flux-siem.md` § 5) : doublon Discord, pas de vrai « résolu » |
| Kyverno (contrôle d'admission, rejets) | Refuser les déploiements non conformes | non construit | **Kyverno non installé** (12-06 16:19) : aucun pod, aucune release Helm, aucune CRD, 0 série `kyverno_*` dans Mimir. Pas de panneau de rejets ; `securite-soc` affiche seulement un encart « non installé » |
| NetworkPolicy `quarantine` | Isolement réseau d'un pod suspect (réponse manuelle : `kubectl label pod … quarantine=true`) | construit et testé | 12-06 14:06:08-14:06:43 : entrée, sortie et DNS coupés puis rétablis sur un pod jetable (voir section 1) ; pas de déclenchement automatique |

---

## 3. CI/CD

Le CI faisant foi (GitHub Actions ou GitLab CI) est **à confirmer avec Mohamed Amine Faik (Axe 1)**, propriétaire de la CI. Rien n'y a été modifié.

**Contexte.**
- Branche locale lue : `CYBER-606-test-lien-jira` (commit `c358699`, 2026-12-06).
- Dépôts distants : `origin` = `github.com/laamri/SafeOps-`, `quantum` = `github.com/QuantumByte2007/SafeOps-`.
- Exécutions GitHub lues par l'API publique, sans jeton, le 12-06 à 13:40 : 255 sur `laamri`, 24 sur `QuantumByte2007`.
- Aucun dépôt GitLab parmi les distants, et `glab` est absent : les exécutions GitLab ne sont pas consultables.

### GitHub Actions : `ci.yml` (workflow `CI`)

| Élément | Rôle | Statut | Preuve |
|---|---|---|---|
| Déclencheur `push` et `pull_request` | Lance la CI à chaque push | construit et testé | exécuté et observé : 137 exécutions `CI` sur `laamri` (2026-11-11 → 12-06) |
| Job `backend` (matrice : api-gateway, queue-service, appointment-service, platform-service, tiko-context) | Installe `tiko-context`, puis `mvn verify` | construit et testé | exécuté et observé, 12-06 13:26 (`laamri`) : échec `Verify` sur appointment-, queue- et platform-service ; api-gateway et tiko-context OK |
| Job `frontend` | `npm ci`, typecheck, tests, build | construit et testé | exécuté et observé : succès le 12-06 à 13:26 |
| Job `stack` (après backend et frontend) | `scripts/start.sh` puis `scripts/smoke.sh`, logs si échec, arrêt | construit non testé | écrit : `skipped` le 12-06 (backend en échec) ; exécutions antérieures non examinées |
| Bilan des 137 exécutions `CI` | — | — | 110 échecs, 27 annulées, **aucune réussite** parmi les exécutions lues |

### GitHub Actions : `cd.yml` (workflow `CD`)

| Élément | Rôle | Statut | Preuve |
|---|---|---|---|
| Déclencheur `workflow_run` (CI réussie sur `main` ou `develop`) et lancement manuel | Lance la CD | construit et testé | exécuté et observé : `laamri` 2 exécutions `skipped` (11-11, 11-17) ; `QuantumByte2007` 2 lancements manuels sur `feature1` le 11-29 (1 échec, 1 succès) |
| Job `publish` (5 images vers GHCR, tags SHA) | Construit et publie les images | construit et testé | exécuté et observé : 11-29 (`QuantumByte2007`), 5 jobs `Publish` réussis (api-gateway, queue-, appointment-, platform-service, frontend) |
| Job `deploy` (environnement `production`, `kubectl set image`, `rollout status`) | Déploie sur un cluster distant | construit non testé | écrit : `skipped` dans toutes les exécutions lues. La ligne 142 déploie encore `profile-notification-service`, absent du dépôt : échec probable à la 4ᵉ image |

### GitHub Actions : autres workflows (présents sur GitHub, absents de la branche locale)

| Élément | Rôle | Statut | Preuve |
|---|---|---|---|
| `ci-dev.yml` (branche `feature1`) | CI de développement | construit et testé | exécuté et observé : 38 exécutions sur `laamri` (25 réussies, 13 échecs, 11-29 → 12-02). Contenu non lu |
| `sonar-remediate.yml` (branche `feature1`) | Correction de constats SonarCloud | construit et testé | exécuté et observé : 2 échecs (`laamri`), 2 succès (`QuantumByte2007`), 12-01. Contenu non lu |
| Dependabot (Maven, Docker, npm, GitHub Actions) | Mises à jour de dépendances | construit et testé | exécuté et observé : 73 exécutions sur `laamri`, de 11-11 à 12-02 |
| `SafeOps CI Pipeline` (ancien nom probable du workflow CI) | CI | construit et testé | exécuté et observé : 1 exécution réussie le 11-11 (`laamri`), la seule réussite de CI parmi les exécutions lues |

### GitLab CI : `.gitlab-ci.yml`

Étapes `test`, `build`, `scan`, `deploy`. Toutes **écrites** : aucune exécution consultable.

| Élément | Rôle | Statut | Preuve |
|---|---|---|---|
| `test` : `backend-test` (Maven), `frontend-test` (Node 22) | Tests | construit non testé | écrit : `.gitlab-ci.yml` l. 21-58 |
| `build` : `container-build` | Construit les images, push sur `develop` et `main` | construit non testé | écrit : l. 60-110 |
| `scan` : `container-scan` (Trivy, CRITICAL et HIGH bloquants) | Scan des images | construit non testé | écrit : l. 112-138 |
| `scan` : `kubeconform` | Validation des manifests `k8s/` | construit non testé | écrit : l. 140-153 |
| `scan` : `kind-smoke` | Cluster kind éphémère, `kubectl apply -k k8s/` | construit non testé | écrit : l. 155-202. Lignes 184-190 : 7 mots de passe de test passés en `--from-literal`, versionnés (valeurs non reproduites) |
| `deploy` : `deploy-production` (manuel) | Déploiement en production | construit non testé | écrit : l. 204-234, `when: manual`. Utilise `profile-notification-service` (8 occurrences dans le fichier) et `staff-admin` (5) |

### Non construit

| Élément | Rôle | Statut | Preuve |
|---|---|---|---|
| Observabilité des pipelines (métriques, logs, traces des exécutions dans Mimir, Loki, Tempo) | Suivre la CI dans la stack | non construit | aucune série ni aucun log de CI dans Mimir ou Loki ; runners hors cluster ; options dans `cicd-etat-des-lieux.md`. Seul un panneau texte saisi à la main existe dans `securite-soc` (12-06 16:20) |
| SAST | Analyse statique du code | non construit | 0 outil (semgrep, CodeQL, Sonar…) dans `ci.yml`, `cd.yml`, `.gitlab-ci.yml` ; `sonar-remediate` existe sur `feature1` (non lu) |
| Détection de secrets | Bloquer un secret commité | non construit | 0 gitleaks ou trufflehog dans les fichiers lus |
| SBOM | Inventaire des composants des images | non construit | 0 syft ou CycloneDX dans les fichiers lus |
| Alerte sur pipeline en échec | Prévenir l'équipe | non construit | rien dans Alertmanager ni dans Discord ; seulement les notifications par défaut de GitHub |

---

## Incertitudes restantes

1. **Affichage dans le salon Discord.** Seuls les envois acceptés sont vus (compteurs d'Alertmanager, « POST OK » de Falcosidekick), pas le salon : pas d'accès au client Discord.
2. **Compteur d'envois d'Alertmanager.** Il valait 2 le 12-05 (alerte et « résolu »), et 0 aujourd'hui à 13:38, alors que `mimir-0` n'a pas redémarré depuis le 12-05 à 12:24. Cause non établie : probablement une remise à zéro des métriques propres au tenant.
3. **Wazuh dashboard.** Seule la page de connexion répond. Aucune connexion n'a été faite : les comptes sont dans `wazuh-docker/`, hors du périmètre de lecture.
4. **Branche sécurité d'alloy-node.** Contrôle de bout en bout le 12-03 seulement. Le refaire crée un événement (un mauvais mot de passe Keycloak), donc il faut un accord.
5. **Traces RabbitMQ.** 0 span de messagerie sur 24 h. On ne sait pas si aucun message n'a circulé, ou si l'agent n'instrumente pas ces échanges.
6. **GitLab CI.** Aucune exécution consultable : pas de dépôt GitLab parmi les distants, `glab` absent.
7. **Job `stack` de `ci.yml`.** Seules les deux dernières exécutions ont été examinées (`skipped`). On ne sait pas s'il a déjà tourné.
8. **Workflows `ci-dev.yml` et `sonar-remediate.yml`.** Ils existent sur la branche `feature1`, pas dans la branche locale. Leur contenu n'a pas été lu : un SAST (SonarCloud) pourrait y être en place.
9. **CI faisant foi.** GitHub Actions, GitLab CI, ou `ci-dev` sur `feature1` : à confirmer avec Mohamed Amine Faik (Axe 1).
10. **Réglages des plateformes.** Branches protégées, approbation de l'environnement `production`, runners : non visibles sans accès administrateur.
11. **Quatre tableaux historiques** (`falco-alerts`, `plateforme-vue-ensemble`, `sante-stack`, `tiko-pods`) : chargés, mais non recontrôlés depuis le 12-03.
12. **Bruit Docker Desktop dans Falco.** L'absence de bruit sur 24 h depuis le filtre du 12-05 n'a pas été recomptée.
13. **postgres-exporter en superutilisateur.** Il lit les identifiants du superutilisateur de `tiko-env`. Un rôle dédié `pg_monitor` serait plus sûr, mais il faut créer un utilisateur dans la base : non fait (hors périmètre de la tâche).
14. **Quarantaine et connexions établies.** Les nouvelles connexions sont coupées (testé) ; une connexion déjà ouverte au moment de la pose du label n'a pas été testée.
15. **Autres faux positifs 100106.** Quelques anciens événements RabbitMQ venaient de `rabbitmqctl` ou `beam.smp`, non couverts par l'exception. Le serveur `httpd` de busybox déclenche aussi 100106 (vu pendant le test NetworkPolicy, 12-06 14:04-14:06).
16. **Heure des événements Falco décalée.** Le 12-06 à 16:21:31, un événement Falco a été daté de 14:31:31 (1 h 50 de retard), alors que les horloges du poste, du nœud et du pod Falco concordent. Wazuh, qui date à la réception, est juste. Cause probable, non établie : la VM Docker Desktop a été suspendue, et Falco garde l'heure de démarrage du noyau mesurée à son lancement (14:01:43). Effet : dans Loki et Grafana, les événements récents apparaissent dans le passé ; sur « 15 dernières minutes », les panneaux restent vides. **Corrigé le 12-06 à 16:24:31** (accord de Hiba) : redémarrage du DaemonSet `falco` (même révision 9). Nouvel événement à 16:25:15.34 : même heure dans Falco, Loki et Wazuh. Reste à confirmer : la cause (mise en veille) et si le décalage revient après une prochaine mise en veille.
17. **Agent Wazuh : points non vérifiés.** Enrôlement sans mot de passe (réglage actuel du manager) : n'importe quelle machine du réseau Docker peut s'enrôler. Après un redémarrage du pod, la clé n'est pas conservée (pas de volume) : le ré-enrôlement sous le même nom n'a pas été testé (réglages `force` par défaut du manager). Les logs des pods arrivent en format CRI brut : doublons possibles avec la branche syslog d'alloy-node pour Keycloak et la gateway, non vérifié. Le script `0-wazuh-init` de l'image sort en code 1 faute d'`authd.pass` (sans effet constaté).
