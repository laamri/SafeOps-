# Flux SIEM : Falco, Falcosidekick, syslog, Wazuh, règles, Discord (état au 2026-12-04, 20:45 ; mis à jour le 2026-12-05, 20:45, puis le 2026-12-06, 16:20)

Texte seulement, pas de dessin. Ce tableau sert de base pour redessiner le diagramme 2.

Valeurs de la colonne « Où » :
- **cluster** : les deux bouts sont dans le cluster kind `tiko` ;
- **cluster → Wazuh** : du cluster vers les conteneurs Wazuh, hors cluster ;
- **Wazuh** : entre conteneurs Wazuh (Docker Compose, hors cluster) ;
- **poste** : depuis le poste de Hiba ;
- **→ externe** : sortie vers Internet.

Le passage du cluster vers Wazuh se fait par le réseau Docker `kind`. Le manager y a été relié à la main (`docker network connect`), et `observability/scripts/wazuh-kind-network.sh` le vérifie. Constaté en passe 20:45 avec `docker network inspect kind` : `tiko-control-plane` 172.20.0.2, `single-node-wazuh.manager-1` 172.20.0.3.

Les valeurs de « Vérifié comment » (passe 20:45, mission, non vérifié) sont les mêmes que dans `flux-observabilite.md`. Aucun secret, aucune URL de webhook.

## 1. Détection et transport

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| Noyau de la VM Docker Desktop (appels système) | Falco (`modern_ebpf`) | événements système | eBPF (pas de réseau) | cluster | passe 20:45 : 44 événements Falco dans Loki sur 1 h. Falco voit **tout le noyau de la VM**, donc aussi des processus hors kind (voir § 4) |
| Falco | Falcosidekick (Service `falco-falcosidekick`) | événement JSON | HTTP:2801 (`http_output` de la ConfigMap `falco`) | cluster | passe 20:45 : `siem-chain-check.sh` OK à 20:35:38 |
| Falcosidekick | Wazuh manager (`single-node-wazuh.manager-1`) | événements Falco, Notice et plus, JSON dans un message syslog | syslog UDP:514 | cluster → Wazuh | passe 20:45 : `siem-chain-check.sh`, alerte 100113 reçue dans Wazuh pour le jeton du test ; compteur syslog de Falcosidekick : 22 envois ok, 0 échec |
| alloy-node (branche sécurité) | Wazuh manager | lignes Keycloak `[org.keycloak.events]` et rejets JWT de la gateway | syslog RFC5424 UDP:514 (`udp4`) | cluster → Wazuh | mission (alertes 100121, 100122, 100130, 100131). **Non refait en passe 20:45** : aucune alerte `keycloak` ni `api_gateway` aujourd'hui, car aucun échec de connexion ni 401 |
| Falcosidekick | Loki | événements Falco | HTTP:80 | cluster | passe 20:45 (voir `flux-observabilite.md`) |
| Falcosidekick | Discord | événements de priorité Warning et plus (`minimumpriority: warning`) ; Falcosidekick n'envoie **pas** à Alertmanager (choix documenté, § 5) | HTTPS:443 (webhook en `existingSecret`, non lu) | cluster → externe | passe 20:45 : `Discord - POST OK (204)` à 20:17:22, 20:17:27 et 20:36:19 ; compteur discord : 2 envois ok à 20:35, 0 échec. 12-05 : `POST OK` à 19:46:27-28 (cas positif de la modification 1) et à 20:28:06 (lecture de `/etc/shadow` dans `postgres`, tâche A4-5). **Affichage dans le canal non vérifié** |
| Test de chaîne (poste) | Falcosidekick | événement Debug « SIEM chain health check » | `port-forward`, puis HTTP:2801 | poste → cluster | passe 20:45 : Discord non notifié par le test (compteur inchangé) |

## 2. Dans Wazuh (hors cluster)

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| Écoute syslog du manager | décodeurs puis règles locales | messages reçus | UDP:514, publié aussi sur l'hôte (`0.0.0.0:514/udp`) | Wazuh | passe 20:45 : `analysisd` a reçu 315 événements, décodé 314, rejeté 0 |
| Manager | `alerts.json` | alertes notées (100100 à 100131) | fichier local | Wazuh | passe 20:45 : 100113 du test présente ; 100114 vue une seule fois aujourd'hui, à 17:46:07 (test réel du matin) |
| Manager | Wazuh indexer | alertes à indexer | HTTPS:9200 (interne au Compose) | Wazuh | **non vérifié**. L'indexer répond (401 sans identifiants, `https://localhost:9200`), mais l'arrivée des alertes dans l'index n'a pas été contrôlée |
| Wazuh indexer | Wazuh dashboard | recherche et visualisation | HTTPS:9200 (interne) | Wazuh | **non vérifié** (dashboard non ouvert avec un compte) |
| Poste de Hiba | Wazuh dashboard | consultation | HTTPS:8443 de l'hôte → 5601 du conteneur | poste → Wazuh | passe 20:45 : page de connexion → 200. Connexion non faite |
| Poste de Hiba | API du manager | administration | HTTPS:55000 (publié sur l'hôte) | poste → Wazuh | non vérifié (non utilisé) |

## 3. Règles

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| `observability/values/falco.yaml` (`customRules`) | Falco (`/etc/falco/rules.d/tiko-rules.yaml`, `tiko-exceptions.yaml`) | règles Tiko : pod privilégié, écriture de fichier sensible, lecture de `/etc/shadow` ou `/etc/gshadow` (depuis le 12-06), exception des démons Wazuh, filtre du bruit Docker Desktop (§ 4), exception de la sonde RabbitMQ (§ 6) | Helm (release `falco`, **révision 9** depuis le 12-06 à 14:01:36), puis ConfigMap montée | cluster | 12-06 : validation `falco -V` (`successful: true`, 0 avertissement) ; tests du § 6 |
| `siem/local_rules.xml`, `siem/local_decoder.xml` | manager (`/var/ossec/etc/rules`, `/var/ossec/etc/decoders`) | décodeurs et 23 règles (100100 à 100131, dont 100120 au niveau 0) | script `observability/scripts/wazuh-deploy-rules.sh` (remplace le `docker cp` à la main ; mode d'emploi dans `siem/README.md`) | poste → Wazuh | 12-06 : vraie copie de 100116, `--rollback` puis redéploiement, entre 11:14 et 11:20 → `local_rules` f63f18a7…, 8480 règles chargées ; sauvegardes dans `~/tiko-backups/wazuh-rules/` |

## 4. Contrôles faits dans cette passe

- **Contrôle négatif de la règle « pod privilégié ».**
  - Les pods privilégiés légitimes (`kube-proxy` démarré à 19:40:17, `falco` à 19:42:54) ont démarré **avant** Falco, ou sont Falco lui-même. Leur absence d'alerte ne prouve donc rien.
  - Test fait : pod jetable `neg-priv-test`, `privileged: true`, dans `kube-public` (namespace de la liste `tiko_platform_namespaces`), démarré à 20:34:49, supprimé à 20:36.
  - Résultat : 0 ligne Falco, 0 message Discord lié, 0 alerte Wazuh, 0 ligne Loki pour ce pod.
- **Messages Discord de Falcosidekick depuis 19:40 : aucun ne vient d'un pod privilégié.**
  - 20:17:22 et 20:17:27 : « Clear Log Activities » (Warning). Ouverture de `/var/log/dpkg.log` dans un snapshot containerd de Docker Desktop, sur l'hôte de la VM, sans namespace Kubernetes.
  - 20:36:19 : « Drop and execute new binary in container » (Critical), processus `esbuild`, sans conteneur ni namespace Kubernetes.
  - Ces deux règles par défaut se déclenchent sur l'activité Docker Desktop hors kind : **du bruit probable dans Discord**. Exception non créée : à décider.
- **Mise à jour du 12-05 : ce bruit est filtré.**
  - Constat dans Loki, du 12-04 19:40 au 12-05 14:28 : 8 événements de ces deux règles, tous sans pod ni namespace Kubernetes.
  - Correctif (validé par Hiba) : la macro `tiko_k8s_context` est ajoutée aux deux règles. Elles ne réagissent plus qu'aux événements qui portent un pod ou un namespace Kubernetes. Falco révision 7, 19:33:33.
  - Vérifié : 0 événement et 0 message Discord de 19:34:47 à 19:45:32. Le cas positif dans `tiko` est toujours détecté (19:46:19-23 : Wazuh 100107 ×2 et 100102, 3 messages Discord).
  - Non vérifié : l'absence de bruit sur 24 h. Ces deux règles ne voient plus rien hors des pods (nœud kind, conteneurs Wazuh, autres projets Docker).

## 5. Non construit

| Source | Destination | Ce qui circulerait | Protocole:port | Où | Statut |
|---|---|---|---|---|---|
| Agent Wazuh (DaemonSet) | manager | inventaire, SCA | TLS:1514 | cluster → Wazuh | non construit (désactivés dans l'agent du 12-06 ; FIM et logs des pods : voir § 7) |
| Alertmanager | Wazuh | alertes Mimir | webhook | cluster → Wazuh | non construit |
| Falcosidekick | Alertmanager (intégré à Mimir) | événements Falco transformés en alertes | HTTP:9009 (`/alertmanager/api/v2/alerts`, sortie `alertmanager` de Falcosidekick) | cluster | **non construit, choix documenté (12-06)**. Construit en plus de la sortie Discord directe, chaque événement Warning arriverait deux fois sur Discord. Il faudrait donc supprimer la sortie directe, vérifiée et fiable. Un événement Falco est ponctuel : il n'a pas de vraie fin, donc pas de vrai « résolu » (seule une expiration). Gain possible : regroupement, silences, une seule route vers Discord. À reprendre si l'on veut que tout passe par Alertmanager |
| Wazuh | Discord, Jira | alertes de niveau 10 ou 12 et plus | intégrations `ossec.conf` | Wazuh → externe | non construit (proposition dans `ecarts-et-manques.md`) |
| Wazuh | Active Response | blocage, arrêt de processus | par l'agent | Wazuh → cluster | non construit. La quarantaine réseau existe, mais elle est **manuelle** (label `quarantine=true`, § 6 et `docs/runbook-shell-suspect.md`) |

## 6. Mises à jour du 2026-12-06

Chaque ligne a été appliquée puis vérifiée sur le cluster ce jour-là (détail et heures dans `journal-claude-code.md`). Rien n'est commité.

| Élément | Fichier du dépôt | Déploiement | Vérifié |
|---|---|---|---|
| Règle d'alerte `DeploymentWithoutReplica` (Deployment applicatif à 0 réplique disponible, `for: 1m`, `critical`) | `observability/charts/mimir/rules/kubernetes.yaml` | release `mimir` **révision 10** (12-05, 20:30:09) | scale à 0 : alerte au bout de 4 min 22 s, « résolu » 4 min 49 s après le retour (12-05) |
| Exception Falco `tiko_rabbitmq_diagnostics_probe` sur « Redirect STDOUT/STDIN to Network Connection in Container ». Trois champs : `container.name=rabbitmq`, `proc.name=erl_child_setup`, `proc.aname[3]=rabbitmq-diagno` (nom de `rabbitmq-diagnostics` tronqué à 15 caractères) | `observability/values/falco.yaml` (`tiko-exceptions.yaml`) | release `falco` **révision 9** (12-06, 14:01:36) | 10 × `rabbitmq-diagnostics -q ping` (14:02:21-14:02:56) → 0 événement. Une vraie redirection (`nc <hôte> 5672 -e /bin/true`) reste détectée dans `rabbitmq` et `postgres` et arrive dans Wazuh en 100106 (14:03:33) |
| NetworkPolicy `quarantine` : tout pod `quarantine=true` du namespace `tiko` perd entrée, sortie et DNS | `observability/security/quarantine-networkpolicy.yaml`, cible `make quarantine` | `kubectl apply` (12-06, 14:04:55) | kindnet applique les NetworkPolicy (test de refus, 14:04:25). Pod jetable : coupé à 14:06:08, rétabli à 14:06:43. Connexion déjà ouverte : non testée |
| postgres-exporter **v0.21.1** (`quay.io/prometheuscommunity/postgres-exporter`), identifiants lus depuis le Secret existant `tiko-env` | `observability/exporters/postgres-exporter.yaml`, cible `make exporters` | `kubectl apply` (12-06, 13:58:41) | `pg_up = 1`, 617 séries `pg_*` dans Mimir (14:00:35) |
| Métriques RabbitMQ (plugin `rabbitmq_prometheus`, port **15692**) : Service annoté `prometheus.io/scrape` et `prometheus.io/port` | `k8s-local/apps.yaml` (Service `rabbitmq`) | `kubectl apply` du seul document (13:53:04) | `up{job="tiko/rabbitmq"} = 1`, 220 séries `rabbitmq_*` (13:54:58) |
| Métriques Keycloak (`KC_METRICS_ENABLED=true`, port de management **9000**) : Service annoté | `k8s-local/apps.yaml` (Deployment et Service `keycloak`) | `kubectl apply` des deux documents (13:55:24) | `up{job="tiko/keycloak"} = 1`, 62 séries `jvm_*` (13:57:57) |
| Tests de la chaîne SIEM | — | — | `kubectl exec -it` dans `frontend` → Wazuh **100100** (14:07:41) ; lecture de `/etc/shadow` dans un pod jetable → Wazuh **100116** (14:07:47) |

**Falcosidekick → Alertmanager : non construit, choix documenté.** Les événements Falco vont à Loki, à Wazuh (syslog) et à Discord (Warning et plus), jamais à l'Alertmanager de Mimir. Les raisons sont au § 5 : le double envoi sur Discord, et l'absence de vrai « résolu » pour un événement ponctuel.

**Effet de bord noté.** Le serveur `httpd` de busybox, lancé pour le test NetworkPolicy, a déclenché 10 alertes Wazuh 100106 (14:04-14:06). C'est le fonctionnement normal de cet outil (il branche la socket sur stdin et stdout), pas une attaque.

**Réponse à incident.** Procédure : `docs/runbook-shell-suspect.md`. Modèle de postmortem : `docs/postmortem-modele.md`. L'exercice avec l'Axe 5 reste à jouer.

## 7. Agent Wazuh dans le cluster (CYBER-607, 2026-12-06)

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| Agent `wazuh-agent` (DaemonSet, 4.14.11, namespace `wazuh-agent`) | manager `172.20.0.3` | enrôlement (sans mot de passe : `use_password no` côté manager) | TCP:1515 | cluster → Wazuh | 16:30:04 « Valid key received » ; agent `001 k8s-tiko-control-plane` |
| Agent | manager | événements chiffrés (FIM, logs des pods, keepalive) | TCP:1514 | cluster → Wazuh | 16:30:24 connecté ; 16:31:37 `Active` ; 1 472 messages envoyés |
| `/etc`, `/usr/bin`, `/usr/sbin` du nœud (lecture seule) | agent (syscheck, temps réel) | changements de fichiers | inotify (pas de réseau) | cluster | fichier jetable dans `/etc` → 554 et 553 dans `alerts.json` et l'indexer (16:31:49, 16:31:59) |
| `/var/log/pods` du nœud (lecture seule) | agent (logcollector) | logs des conteneurs, sauf ceux de l'agent | lecture de fichiers | cluster | 148 fichiers suivis ; pas encore de règle dédiée |

Pas d'Active Response. Manifeste : `observability/security/wazuh-agent.yaml` (`make wazuh-agent`).
