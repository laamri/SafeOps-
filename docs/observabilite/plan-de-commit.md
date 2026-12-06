# Plan de commit (mis à jour le 2026-12-06, 16:20 ; rien n'est commité)

Source : `git status --porcelain -uall` du 2026-12-06 à 16:16, sur la branche `CYBER-606-test-lien-jira`. 47 entrées : 12 fichiers suivis modifiés et 35 fichiers nouveaux, dont `docs/runbook-shell-suspect.md` et `docs/postmortem-modele.md`. La version du 2026-12-03 est sauvegardée hors du dépôt (`scratchpad/backups/jira/plan-de-commit.avant-06-12.md`).

Ce plan **propose** des commits ; il n'en exécute aucun. Un commit = un sujet. Avant chaque commit, contrôle conseillé :

```powershell
git diff --cached
```

## Nouveautés du 2026-12-06 (déjà appliquées au cluster, vérifiées)

- Règle d'alerte `DeploymentWithoutReplica` : `observability/charts/mimir/rules/kubernetes.yaml`, release `mimir` révision 10 (12-05, 20:30).
- Falco révision 9 : exception RabbitMQ `tiko_rabbitmq_diagnostics_probe` (3 champs : `container.name`, `proc.name`, `proc.aname[3]`) dans `observability/values/falco.yaml`.
- postgres-exporter v0.21.1 : `observability/exporters/postgres-exporter.yaml`.
- NetworkPolicy `quarantine` : `observability/security/quarantine-networkpolicy.yaml`.
- Métriques RabbitMQ (port 15692) et Keycloak (port 9000) : `k8s-local/apps.yaml`.
- Cibles `exporters` et `quarantine` : `observability/Makefile`.
- Runbook et modèle de postmortem : `docs/runbook-shell-suspect.md`, `docs/postmortem-modele.md`.

## Commits proposés (dans cet ordre)

| # | Sujet | Fichiers | Message proposé | Contrôle des secrets (12-06) |
|---|---|---|---|---|
| 1 | Protection | `.gitignore` | `chore(gitignore): ignore local backups and key material` | Aucun secret. À faire **en premier** |
| 2 | Déploiement local de l'application | `k8s-local/apps.yaml`, `k8s-local/load.sh` | `chore(k8s-local): kind cluster tiko, OTel opt-out, RabbitMQ uid fix, RabbitMQ/Keycloak metrics, Keycloak events` | Aucune valeur : les identifiants passent par `secretKeyRef` (`tiko-env`, `tiko-secrets`). La ligne 34 (`db_password="$3"`) est un paramètre de fonction shell, pas une valeur. `load.sh` lit `.env` sans le contenir. **Décision ouverte** : garder ou non `LOGGING_LEVEL_MA_ENSA_APIGATEWAY_AUTH_WEB=DEBUG` (gateway). Ce fichier mélange plusieurs sujets ; pour les séparer, il faut `git add -p` (facultatif) |
| 3 | Collecte (Alloy, Grafana, Mimir) | `observability/values/alloy-node.yaml`, `observability/values/alloy-cluster.yaml`, `observability/values/grafana.yaml`, `observability/charts/mimir/templates/configmap.yaml` | `feat(observability): security log branch to Wazuh, annotation-based scraping, logs<->traces links, external URLs` | Aucun secret. `alloy-node.yaml:113` : `credentials = local.file.sa_token.content`, une référence au jeton monté du ServiceAccount, pas une valeur. `grafana.yaml:2-4` : nom du Secret et nom de clé seulement |
| 4 | Règles et exceptions Falco | `observability/values/falco.yaml` | `feat(falco): Tiko rules (privileged pod, sensitive write, shadow read) and narrow exceptions (Wazuh daemons, Docker Desktop noise, RabbitMQ probe)` | Aucun secret. Ligne 12 : nom du Secret Discord (`existingSecret`), pas l'URL du webhook |
| 5 | Alertes Mimir | `observability/charts/mimir/rules/kubernetes.yaml`, `observability/charts/mimir/rules/services-et-securite.yaml`, `observability/charts/mimir/alertmanager/inhibit-rules.yaml`, `observability/scripts/alertmanager-inhibit.sh` | `feat(alerting): convention-based alert rules (workloads, DeploymentWithoutReplica, RED, data stores, security chain) and CrashLoop inhibition` | Aucun secret. Le script lit le Secret en mémoire, sans l'écrire ni l'afficher. Les seuils restent des propositions |
| 6 | Exporters et quarantaine | `observability/exporters/postgres-exporter.yaml`, `observability/security/quarantine-networkpolicy.yaml`, `observability/Makefile` | `feat(observability): postgres-exporter v0.21.1, quarantine NetworkPolicy, make targets` | Aucune valeur : l'exporter lit `tiko-env` par `secretKeyRef`. Le `Makefile` contient aussi les cibles des tableaux et `otel-inject` (même fichier : à séparer avec `git add -p` si l'on veut un commit par sujet) |
| 7 | Tableaux Grafana | `observability/dashboards/securite-soc.json`, `services-red.json`, `sante-stack.json`, `sante-smartqueue.json`, `plateforme-vue-ensemble.json` | `feat(dashboards): security, RED, stack-health and SmartQueue health dashboards` | Aucun secret |
| 8 | SIEM Wazuh | `siem/local_rules.xml`, `siem/local_decoder.xml`, `siem/README.md`, `observability/scripts/siem-chain-check.sh`, `observability/scripts/wazuh-kind-network.sh`, `observability/scripts/wazuh-deploy-rules.sh` | `feat(siem): Falco/Keycloak/JWT decoders, 23 MITRE-mapped rules, rule deploy script, chain health check` | Aucun secret. Les scripts ne lisent ni n'affichent les mots de passe de Wazuh. Fin de ligne : `git ls-files --eol` donne LF dans l'index et sur le disque (`core.autocrlf=true`, le commit reste en LF) ; l'avertissement « LF will be replaced by CRLF » ne concerne que la copie de travail |
| 9 | Réponse à incident | `docs/runbook-shell-suspect.md`, `docs/postmortem-modele.md` | `docs(security): suspicious shell runbook (CYBER-606) and blameless postmortem template` | Aucun secret. L'exercice avec l'Axe 5 reste à jouer |
| 10 | Documentation Axe 4 | `docs/observabilite/journal-claude-code.md`, `etat-avancement.md`, `plan-de-commit.md`, `cicd-etat-des-lieux.md`, `docs/observabilite/schemas/` (9 fichiers), les 4 images `docs/observabilite/diagramme-*.jpg/png` | `docs(observability): real-state diagrams, flows, final status, work log` | Aucune valeur secrète. Le journal cite des emplacements de secrets et des noms de clés, jamais une valeur. Garder le journal dans le dépôt : à décider |

## À exclure ou à corriger avant tout commit

| Élément | Constat (12-06, valeurs jamais affichées) | Action proposée |
|---|---|---|
| `.gitlab-ci.yml`, lignes **185 à 192** (job de déploiement, `kubectl create secret generic tiko-secrets … --from-literal`) | **9 valeurs secrètes en clair** : `POSTGRES_PASSWORD` (185), `QUEUE_DB_PASSWORD` (186), `APPOINTMENTS_DB_PASSWORD` (187), `PROFILES_DB_PASSWORD` (188), `KC_ADMIN_PASSWORD` (189), `TIKO_CLIENT_PASSWORD` et `TIKO_AGENT_PASSWORD` (190), `TIKO_ADMIN_PASSWORD` (191), `PROVIDER_CLIENT_SECRET` (192). Les lignes 184 à 191 portent aussi des noms d'utilisateur en clair. Fichier **suivi et non modifié** : ces valeurs sont déjà dans l'historique Git (`git blame` : commit `81c8b61c`). Aucune ne correspond aux mots de passe du Secret `tiko-env` du cluster local (comparaison en mémoire) | Fichier de la CI (Axe 1, Mohamed Amine Faik) : ne pas le modifier ici. À lui signaler : passer par des variables CI masquées et protégées, puis **changer ces mots de passe** s'ils servent quelque part (à confirmer : environnement AWS) |
| `backend/queue-service/src/main/resources/application.properties`, ligne **7** (`spring.datasource.password`) | Valeur littérale de 4 caractères (ligne 6 : utilisateur en clair). Le commentaire de la ligne 4 dit qu'elle est surchargée par `SPRING_DATASOURCE_*`. Fichier **suivi et non modifié** (dernier commit le 2026-11-23). Différente des mots de passe de `tiko-env` | Code de l'équipe backend : ne pas le modifier ici. Proposition : remplacer par `${SPRING_DATASOURCE_PASSWORD}` sans valeur par défaut |
| `backend/api-gateway/mvnw.cmd` | Modifié seulement en fin de ligne (`git diff --ignore-cr-at-eol` vide) | Ne pas l'inclure. Le restaurer seulement si Hiba le décide : `git checkout -- backend/api-gateway/mvnw.cmd` |
| `CLAUDE.md` | Instructions de travail de Hiba ; aucun secret | À garder en local ou à partager : décision de Hiba |
| `.env` | Ignoré (`.gitignore`, ligne 1) | Rien à faire |
| `k8s/secret.yaml` | Suivi, non modifié ; placeholders (analyse du 2026-12-04) | Rien à faire ici |
| `../backup-final/`, `C:\Users\hiba\tiko-backups\`, `../wazuh-docker/` | Hors du dépôt | Ne jamais les copier dans le dépôt |

## Commandes (à lancer par Hiba, après relecture)

```powershell
git add .gitignore
```

```powershell
git commit -m "chore(gitignore): ignore local backups and key material"
```

Puis, pour chaque ligne du tableau, dans l'ordre : `git add <fichiers listés>`, `git diff --cached`, puis `git commit -m "<message>"`. Ne jamais faire `git add -A` ni `git add .` : ce serait prendre `mvnw.cmd` et `CLAUDE.md`.
