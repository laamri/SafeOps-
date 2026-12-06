# Inventaire : diagrammes cibles et état réel (2026-12-03, lignes mises à jour le 2026-12-04)

Légende de l'état :
- **V** : construit et vérifié ;
- **C** : construit, non vérifié ;
- **P** : partiel ;
- **A** : absent.

Source : lecture des 3 images de `docs/observabilite/`, du dépôt et du cluster kind `tiko`. Les diagrammes sont un point de départ. La section 4 liste ce qu'il faut ajouter pour une supervision et un SOC complets.

## 1. Diagramme 1 : observabilité

| Élément du diagramme | État | Réalité |
|---|---|---|
| Dépôt Git, Makefile et `versions.env`, Helm (une release par composant), ConfigMaps | V | `observability/` : `Makefile`, `versions.env`, `values/`, `charts/mimir/` |
| CI/CD qui déploie la stack | A | Aucun workflow ne déploie `observability/` (`.github/workflows/cd.yml` ne déploie que l'application) |
| kube-system : API server (métriques, logs, événements) | A | Pas d'audit de l'API server, pas de collecte des événements Kubernetes, pas de scrape de l'API server, d'etcd ni de CoreDNS |
| tiko : logs de tous les pods | V | `alloy-node` lit tous les pods (journal du 2026-12-03) |
| tiko : `/metrics*` des services Java | V | Pas de `/actuator/prometheus` : les métriques JVM, HTTP et DB viennent de l'agent OpenTelemetry (OTLP → alloy-cluster → Mimir) |
| tiko : traces | V | Injection par annotation du namespace `tiko` ; Tempo vérifié pour les 4 services Java |
| Keycloak : logs, événements d'authentification, `/metrics` | P | Événements de connexion et d'administration actifs dans les logs (V) ; métriques Keycloak absentes (A) |
| postgres-0 : métriques via un exporteur | A | Aucun postgres-exporter |
| profile-notification | renommé | Le service réel est `platform-service` |
| Processus du nœud : containerd, kubelet + cAdvisor | V | cAdvisor scrapé par `alloy-node` |
| Noyau Linux : appels système → Falco | V | Falco `modern_ebpf` |
| kube-state-metrics, node-exporter | V | Releases dans `monitoring` |
| postgres-exporter | A | |
| Grafana Alloy en DaemonSet (scrape, logs, événements, OTLP) | P | Scindé en 2 releases : `alloy-node` (DaemonSet : logs, node-exporter, cAdvisor) et `alloy-cluster` (Deployment : kube-state-metrics, OTLP traces et métriques). Événements Kubernetes non collectés |
| ServiceMonitor / PodMonitor | A | Aucun CRD Prometheus Operator : les cibles sont déclarées dans Alloy |
| Mimir : métriques, ruler, PVC | V | Chart local ; ruler avec des règles par convention ; Alertmanager intégré |
| Tempo : traces, PVC | V | |
| Loki : logs, événements, ruler, PVC | P | Logs V ; ruler Loki sans aucune règle (A) |
| Dashboards en code, chargés par le sidecar | V | `dashboards/*.json` + `make dashboards` |
| Grafana : datasources | V | Liens logs ↔ traces actifs (révision 4) |
| Alertmanager séparé | déplacé | Intégré à Mimir (`/alertmanager`) |
| Discord : notifications | V | Alerte de test livrée (compteurs Mimir) |
| Falco + Sidekick | V | Namespace `falco` ; sorties Loki, syslog (Wazuh) et Discord (Warning et plus) |
| Agent Wazuh en DaemonSet | A | Demande la clé d'enrôlement Wazuh (`wazuh-docker/`, hors périmètre) |
| Wazuh SIEM hors cluster | V | Docker Compose `single-node`, alimenté par le syslog de Falcosidekick |
| Équipe : navigateur, port-forward | V | |
| Protection : NetworkPolicy | A | Aucune NetworkPolicy dans le cluster |
| Protection : Secrets (admin Grafana, webhook Discord) | V | Secrets présents ; mot de passe admin Grafana remplacé le 2026-12-03 (tâche e) |
| Protection : RBAC Alloy en lecture seule | P | ClusterRole du chart en get, list et watch, mais large (secrets et configmaps compris) |
| Protection : versions figées | V | `versions.env`, pas de `latest` |
| Protection : accès Grafana authentifié, pas d'anonyme | V | Anonyme refusé : `/api/search` → 401 (revérifié le 2026-12-04 à 20:44) |
| Protection : auto-supervision | P | Règles `StackComponentUnavailable` et `StackScrapeMissing` ; rien ne surveille Mimir lui-même ni Wazuh |

## 2. Diagramme 2 : SIEM Wazuh

| Élément du diagramme | État | Réalité |
|---|---|---|
| Dépôt Git : compose, règles, décodeurs | P | `siem/local_rules.xml` (une règle). Le compose est hors dépôt (`../wazuh-docker/`), sans décodeur |
| Règles locales montées dans le Manager | P | Les règles sont **copiées** dans le volume `single-node_wazuh_etc` (`/var/ossec/etc/rules`), pas montées depuis le dépôt |
| Helm : agent Wazuh et Falco | P | Falco V, agent Wazuh A |
| Namespace `security` | renommé | Namespace réel : `falco` |
| Keycloak : logs des échecs de connexion | P | Dans Loki (V), pas dans Wazuh (A) |
| api-gateway : logs 401, 403, rafales | A | 401 journalisés seulement en DEBUG (sans IP) ; 403 non journalisés (code applicatif) |
| `/var/log/pods` → agent Wazuh (logcollector) | A | Pas d'agent |
| Fichiers sensibles → FIM (syscheck) | A | Pas d'agent |
| Falco + Sidekick → syslog vers le Manager (514/UDP) | P | Le flux a fonctionné le 2026-12-02 (règle 100100). Il repose sur `docker network connect`, désormais vérifié par `observability/scripts/wazuh-kind-network.sh` |
| Agent → Manager (1514/1515 TLS) | A | |
| Alertmanager → webhook Wazuh | A | Wazuh n'a pas de récepteur HTTP natif sans intégration (changement dans `wazuh-docker/`) |
| Manager : décode, corrèle, note | P | Règle 100100 sans décodeur (correspondance sur le texte brut) |
| Active Response (bloquer une IP, arrêter un processus) | A | Sans agent, rien ne peut l'exécuter côté cluster |
| Intégrations Discord et Jira | A | Configurées dans `ossec.conf` (`wazuh-docker/`) : hors périmètre |
| Indexer et Dashboard Wazuh | V | Conteneurs `single-node-wazuh.indexer-1` et `single-node-wazuh.dashboard-1` |
| Réponse du SOC : Discord niveau 10 et plus, ticket Jira, pivot Grafana/Loki, analyse SOC | P | Discord passe par Falcosidekick et Alertmanager, pas par Wazuh ; pas de Jira ; pivot Grafana par les labels `namespace` et `pod` (V) |
| Protection : TLS agent-manager, clé d'enrôlement, mots de passe, rétention, sauvegarde des règles dans Git, accès au dashboard | P | Sauvegarde dans Git partielle (`siem/`) ; le reste est géré dans `wazuh-docker/`, non vérifié |
| UC1 Brute force (Keycloak, 5 échecs/min par IP, niveau 10) | A | → tâche a |
| UC2 Shell dans un conteneur (Falco, niveau 12) | V | Règle 100100 (alerte observée le 2026-12-02) |
| UC3 Accès API anormal (rafales de 401/403, niveau 8) | A | → tâche a (logs) et tâche b (métriques) |
| UC4 Pod instable ou privilégié (Alertmanager + Falco, niveau 9) | V | Mimir `PodCrashLooping` (inhibe `PodNotReady` et `PodRestartingOften`) ; Falco Tiko « Privileged container started » → Wazuh 100114 (testé en réel le 2026-12-04) ; ptrace 100111 testé en réel |
| UC5 Fichier sensible modifié (FIM, niveau 10) | P | Pas d'agent, donc pas de FIM. Falco : ouverture en écriture de fichiers sensibles (100115), liens (100108), suppression massive (100109), testés en réel |

## 3. Diagramme 3 : CI/CD

| Élément du diagramme | État | Réalité |
|---|---|---|
| Push/PR, build et tests | V (équipe) | `ci.yml` : Maven verify, build du frontend, test de fumée en compose |
| SAST, secrets, SCA, scan d'image (Trivy) | P | GitHub Actions : aucun scan. `.gitlab-ci.yml` : Trivy (images) et kubeconform. Pas de gitleaks, de SAST ni de SBOM |
| Build de l'image et push au registre | V (équipe) | `cd.yml` : buildx, GHCR, tags par SHA |
| Déploiement par `helm upgrade` sur kind-tiko | renommé | `cd.yml` déploie avec kubectl sur le cluster distant (`k8s/`) ; en local, `apps.yaml` sans chart |
| Test de fumée `/health` après déploiement | P | Test de fumée en CI sur compose, pas après le déploiement |
| Rapports SARIF, envoi au SIEM | A | |
| Logs, métriques et traces du pipeline → Alloy | A | |
| Événements Kubernetes (rollout) → Alloy | A | |
| Dashboards pipeline et DORA | A | |
| Alertmanager : pipeline en échec | A | |
| Protection : secrets GitHub, actions épinglées par SHA | P | `ci.yml` épingle par SHA ; `cd.yml` par tag (`@v7`, `@v3`, `@v4`) |
| Protection : token minimal, branches protégées, runner isolé | non vérifié | Hors dépôt (réglages GitHub) |

Le diagramme 3 relève surtout de l'axe 1 (pipeline, Mohamed). Seule la partie télémétrie concerne l'axe 4, et elle dépend d'abord des scans de l'axe 1.

## 4. Ce qui manque aux diagrammes pour une supervision et un SOC complets

Cas d'usage SIEM, du risque le plus fort au plus faible pour Tiko (SaaS multi-tenant, données de clients et paiements) :

| Priorité | Cas d'usage | Source | Faisable ici |
|---|---|---|---|
| 1 | UC2 Shell dans un conteneur, exécution de binaire non prévu | Falco | Oui |
| 2 | UC6 Lecture d'un fichier sensible ou recherche de secrets dans un conteneur (`/etc/shadow`, clés) | Falco | Oui |
| 3 | UC1 Brute force sur Keycloak | Événements Keycloak | Oui, si les logs arrivent à Wazuh (Alloy → syslog) |
| 4 | UC7 Action d'administration Keycloak (rôles, clients, utilisateurs) | Événements admin Keycloak | Oui, même chemin |
| 5 | UC8 Contact de l'API Kubernetes depuis un conteneur, outil réseau (nc), effacement de logs | Falco | Oui |
| 6 | UC3 Rafales de 401/403 sur la gateway | Logs de la gateway (DEBUG) et métriques HTTP | Partiel : pas d'IP dans le log ; 403 non journalisés (code de l'équipe) |
| 7 | UC5 Modification de fichiers sensibles | Falco (FIM sans agent) | Partiel : pas de FIM de l'hôte |
| 8 | UC4 Pod instable ou privilégié | Mimir + Falco | Oui (Mimir) ; Falco pour les conteneurs privilégiés |
| 9 | Franchissement entre clients, fraude au paiement, exfiltration, énumération de jetons, abus des pages publiques | Logs applicatifs | Non : il faut des logs applicatifs structurés (code de l'équipe) |
| 10 | Santé de la chaîne SIEM (Falcosidekick vers Wazuh) | Logs de Falcosidekick et compteurs de Wazuh | Oui (tâche d) |

Alertes Mimir à ajouter, par convention :
- rafales de 401 (plus de 20 en 5 min par service) ;
- taux de 5xx ;
- latence p95 ;
- échecs de connexion Keycloak (règle Loki ou métrique dérivée) ;
- Postgres et RabbitMQ indisponibles ;
- Falcosidekick en erreur vers Wazuh.

Tableaux de bord à ajouter :
- vue sécurité (Falco, 401/403, connexions Keycloak) ;
- vue services (RED : taux, erreurs, durée par service) ;
- santé de la stack d'observabilité.

Socle hors diagrammes :
- surveillance du disque `C:` et de l'hôte Docker. `NodeDiskAlmostFull` existe, mais ne couvre que les systèmes de fichiers de la VM WSL. Ni l'espace libre de `C:` ni la taille de `docker_data.vhdx` ne sont surveillés (136 Go le 2026-12-04) ;
- sauvegarde des PVC (Postgres, Keycloak, Mimir) ;
- mot de passe admin Grafana fort (tâche e).
