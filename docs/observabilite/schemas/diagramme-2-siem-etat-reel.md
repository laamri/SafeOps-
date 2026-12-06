# Diagramme 2 : SIEM Wazuh, état réel (mis à jour le 2026-12-04, 20:45)

> **Passe de clôture du 2026-12-04.**
> - Le tableau des flux (ports, « dans le cluster » ou « vers les conteneurs Wazuh hors cluster », preuves) est dans `flux-siem.md`.
> - Chaîne Falco → Wazuh revérifiée à 20:35:38 après le redémarrage de Docker.
> - Contrôle négatif de 100114 fait : pod privilégié dans `kube-public` → aucune alerte.
> - Nouveau bruit Discord : Falco voit aussi l'activité de Docker Desktop hors kind (« Clear Log Activities », « Drop and execute new binary in container »).

À partir de ce document, on redessine le diagramme 2. Les statuts sont ceux du diagramme 1 : vérifié, construit non vérifié, non construit.

## 1. Composants

| Composant | Où | Rôle | Configuré par |
|---|---|---|---|
| Falco 0.45.2 (`modern_ebpf`, règles stables + règles Tiko) | namespace `falco`, DaemonSet | Détecte les comportements anormaux dans les conteneurs (appels système) | `observability/values/falco.yaml` ; règles Tiko dans `customRules` (montées dans `/etc/falco/rules.d`) : `tiko-exceptions.yaml` (exception des démons Wazuh sur `Read sensitive file untrusted`) et `tiko-rules.yaml` (pod privilégié, écriture de fichier sensible) |
| Falcosidekick (2 réplicas) | namespace `falco` | Distribue chaque événement Falco vers Loki, syslog (Wazuh) et Discord (Warning et plus) | `observability/values/falco.yaml` (`falcosidekick.config`) |
| Branche sécurité d'alloy-node | namespace `monitoring` | Recopie vers Wazuh les seules lignes Keycloak (`[org.keycloak.events]`) et les rejets JWT de la gateway | `observability/values/alloy-node.yaml` |
| Événements Keycloak | Keycloak 26 (namespace `tiko`) | Événements de connexion et d'administration écrits dans les logs | activés par `kcadm` (réglages du realm, dans la base Keycloak) ; niveau des succès réglé par `KC_SPI_EVENTS_LISTENER_JBOSS_LOGGING_SUCCESS_LEVEL=info` dans `k8s-local/apps.yaml` |
| Logs de rejet de la gateway | api-gateway (namespace `tiko`) | Ligne `JwtAuthenticationFilter : rejected` à chaque 401 | `LOGGING_LEVEL_MA_ENSA_APIGATEWAY_AUTH_WEB=DEBUG` dans `k8s-local/apps.yaml` (réglage de journalisation, pas de code) |
| Wazuh manager 4.14.11 | conteneur Docker `single-node-wazuh.manager-1`, hors cluster, relié au réseau Docker `kind` (172.20.0.3) | Reçoit le syslog (514/UDP), décode, corrèle, note, écrit `alerts.json` et indexe | `wazuh-docker/` (hors périmètre, non lu) ; décodeurs et règles locales copiés depuis `siem/` |
| Décodeurs locaux | `/var/ossec/etc/decoders/local_decoder.xml` | `falco` (JSON), `keycloak-events` (+ 8 champs), `jwt-rejected` (+ trace_id, url) | `siem/local_decoder.xml` |
| Règles locales | `/var/ossec/etc/rules/local_rules.xml` | 21 règles (100100 à 100115, 100120 à 100131), avec MITRE | `siem/local_rules.xml`, documentées dans `siem/README.md` |
| Wazuh indexer et dashboard | conteneurs `single-node-wazuh.indexer-1` et `.dashboard-1` | Recherche et visualisation des alertes | `wazuh-docker/` |
| Contrôle de la chaîne | poste de Hiba | Vérifie Falco → Wazuh de bout en bout | `observability/scripts/siem-chain-check.sh`, `observability/scripts/wazuh-kind-network.sh` |
| Alertes Mimir de la chaîne | Mimir | Sortie Falcosidekick en échec, export Alloy en échec, composant falco indisponible, métrique absente | `observability/charts/mimir/rules/services-et-securite.yaml`, groupe `security-chain` |

## 2. Flux

| Source → destination | Protocole / port | Contenu | Statut |
|---|---|---|---|
| Noyau (appels système) → Falco | eBPF | événements système des conteneurs | vérifié |
| Falco → Falcosidekick | HTTP (interne au namespace) | événement JSON | vérifié |
| Falcosidekick → Wazuh manager | syslog UDP 514, en-tête ISO8601, corps JSON | événements Falco (Notice et plus) | vérifié : 100100 (vrai shell TTY), 100103 (`cat /etc/shadow`), 100108 à 100111, 100114, 100115 (événements réels), 100113 (test) |
| Falcosidekick → Discord | HTTPS webhook | événements Warning et plus | vérifié (logs « Discord - POST OK », 2026-12-04) ; affichage dans le canal non vérifié |
| Falcosidekick → Loki | HTTP | événements Falco | vérifié |
| Pods Keycloak et gateway → alloy-node → Wazuh | API Kubernetes (logs), puis syslog RFC5424 UDP 514 (appname `tiko-logs`, hostname = pod) | lignes `[org.keycloak.events]` et `JwtAuthenticationFilter : rejected` | vérifié : 100121 et 100122 (6 mauvais mots de passe), 100130 et 100131 (22 faux jetons) |
| Wazuh manager → indexer → dashboard | interne (TLS, `wazuh-docker/`) | alertes | construit non vérifié pendant la mission (le dashboard n'a pas été ouvert) |
| Agent Wazuh (DaemonSet) → manager | 1514/1515 TLS | logs du nœud, FIM, inventaire | non construit |
| Alertmanager → Wazuh | webhook | alertes Mimir | non construit (Wazuh n'a pas de récepteur HTTP sans intégration dans `wazuh-docker/`) |
| Wazuh → Discord, Jira | intégrations `ossec.conf` | alertes de niveau 10 et plus | non construit (`wazuh-docker/`, diff proposé dans `ecarts-et-manques.md`) |
| Wazuh → Active Response | agent | blocage d'IP, arrêt de processus | non construit (pas d'agent) |

## 3. Cas d'usage

| Cas | Règles | Statut |
|---|---|---|
| UC1 force brute sur Keycloak | 100121 (5), 100122 (10, 5 en 60 s, même IP) ; Mimir `KeycloakLoginFailures` | vérifié en réel |
| UC2 shell ou exécution non prévue dans un conteneur | 100100 (12), 100102 (12) | 100100 vérifié en réel ; 100102 par `wazuh-logtest` |
| UC3 accès API anormal (401/403) | 100130 (3), 100131 (8, 20 en 5 min) ; Mimir `UnauthorizedRequestBurst` (par service, 401 et 403) | vérifié en réel (401). Pas d'IP dans le log ; 403 seulement côté métrique |
| UC4 pod instable ou privilégié | 100114 (12, pod privilégié démarré), 100110 (14, évasion), 100111 (10, ptrace) ; Mimir `PodCrashLooping`, `PodRestartingOften`, `PodNotReady` (avec inhibition) | 100114, 100110 (Debugfs) et 100111 vérifiés en réel ; contrôle négatif de 100114 vérifié le 2026-12-04 à 20:34 (pod privilégié dans `kube-public` : 0 événement Falco, 0 Discord, 0 Wazuh) ; Mimir vérifié |
| UC5 fichier sensible modifié | 100115 (12, ouverture en écriture), 100108 (10, liens), 100109 (12, suppression massive) | vérifiés en réel. Pas de FIM (contenu, empreintes), faute d'agent |
| UC6 lecture de secrets | 100103 (12), 100104 (10) | 100103 vérifié en réel ; faux positif du manager Wazuh (lecture de `/etc/shadow` au démarrage) exclu le 2026-12-04 |
| UC7 action d'administration Keycloak | 100123 (8) | ligne réelle injectée par `nc` (décodage et règle vérifiés) ; transport identique à UC1 |
| UC8 API Kubernetes, outil réseau, effacement de logs | 100105 (10), 100106 (12), 100107 (12) | 100106 vu en réel (faux positif attendu : `nc` lancé par `wazuh-kind-network.sh` dans le pod Falcosidekick) ; 100107 par `nc` ; 100105 par `wazuh-logtest` |
| Santé de la chaîne | 100113 (3) + 4 alertes Mimir + script | vérifié (script OK et en échec) |
| Toute règle Falco future de priorité Error ou plus | 100112 (10) | `wazuh-logtest` |

## 4. Écarts avec le diagramme d'origine

| Écart | Type |
|---|---|
| Namespace `security` → `falco` | renommé |
| Règles « montées » dans le manager → **copiées** par `docker cp` dans le volume `single-node_wazuh_etc` (procédure dans `siem/README.md`) | renommé |
| Logs Keycloak et gateway par l'agent Wazuh (logcollector) → par alloy-node en syslog, sans agent | déplacé |
| Décodeurs locaux (`siem/local_decoder.xml`) | ajouté (le diagramme n'en montrait pas) |
| Cas d'usage UC6, UC7, UC8, règle générique, santé de la chaîne | ajouté |
| Règles Falco propres au projet (`customRules`) : pod privilégié, écriture de fichier sensible, exception Wazuh | ajouté |
| Format syslog d'Alloy : RFC5424 obligatoire (les lignes RFC3164 sont décodées mais n'alertent pas) | ajouté (contrainte découverte) |
| Agent Wazuh, FIM (syscheck), Active Response, webhook Alertmanager → Wazuh, intégrations Discord et Jira de Wazuh | absent |
| Discord niveau 10 et plus « depuis Wazuh » → Discord depuis Falcosidekick (Warning et plus) et depuis Alertmanager | déplacé |

## 5. Où chaque élément est configuré

- **Règles Falco Tiko** : `observability/values/falco.yaml`, clé `customRules`. Liste `tiko_platform_namespaces` = namespaces exclus (même convention que les règles Mimir).
- **Sorties Falco** : `observability/values/falco.yaml`, `falcosidekick.config` : `syslog` (hôte `single-node-wazuh.manager-1`, 514, udp, json), `loki`, `discord.minimumpriority: warning`.
- **Accès réseau au manager** : le conteneur est relié au réseau Docker `kind`. Vérifier, ou rebrancher avec `--apply`, par `observability/scripts/wazuh-kind-network.sh`.
- **Lignes de sécurité vers Wazuh** : `observability/values/alloy-node.yaml`, `loki.process "security"` (filtre par motif) puis `otelcol.exporter.syslog "wazuh"` (`udp4`, `rfc5424`).
- **Décodage et règles** : `siem/local_decoder.xml` et `siem/local_rules.xml`, déployés par `docker cp` puis `wazuh-logtest`, puis redémarrage du seul manager (`siem/README.md`, § 3).
- **Écoute syslog du manager** (514/UDP, réseau autorisé 172.16.0.0/12) : dans `ossec.conf`, sous `wazuh-docker/`, non lu.
