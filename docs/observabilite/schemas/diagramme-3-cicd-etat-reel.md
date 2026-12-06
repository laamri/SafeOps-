# Diagramme 3 : CI/CD, état réel (mis à jour le 2026-12-04, 20:45)

> Passe de clôture du 2026-12-04 : le tableau des flux (source, destination, protocole, « non vérifié » en réel pour tous) est dans `flux-cicd.md`. Les fichiers de pipeline ont été relus ; rien de ce document ne change.

À partir de ce document, on redessine le diagramme 3. Le pipeline relève de l'axe 1 (équipe) ; l'axe 4 n'a modifié aucun workflow, ce document est un constat en lecture seule. Les statuts sont ceux des diagrammes 1 et 2 : vérifié, construit non vérifié, non construit.

## 1. Composants

| Composant | Où | Rôle | Configuré par |
|---|---|---|---|
| GitHub Actions, workflow `CI` | `.github/workflows/ci.yml` | À chaque push ou pull request : jobs `backend` (Maven verify, après installation de la librairie partagée `tiko-context`), `frontend` (build Node), `stack` (démarrage complet en Docker Compose avec un `.env` aux secrets aléatoires, test de fumée : démarrage à vide, en-têtes forgés, inscription par la gateway) | `ci.yml`, actions épinglées par SHA |
| GitHub Actions, workflow `CD` | `.github/workflows/cd.yml` | Après une CI réussie (`workflow_run`) ou à la main : job `publish` (buildx, connexion GHCR, tags par SHA, build et push) puis job `deploy` (environnement `production`, kubectl, accès au cluster, pull GHCR, rollout des images taguées par SHA) | `cd.yml`, actions épinglées par tag (`@v7`, `@v3`, `@v4`) |
| GitLab CI | `.gitlab-ci.yml` (oublié dans la version du 2026-12-03) | Stages `test` (Maven, frontend), `build` (buildx, push sur `develop`/`main`), `scan` (**Trivy** sur les images, CRITICAL et HIGH, échec si trouvé ; **kubeconform** sur `k8s/` ; **kind-smoke** : cluster kind éphémère et `kubectl apply -k k8s/`), `deploy` (production, manuel) | `.gitlab-ci.yml` ; noms `profile-notification-service` et `staff-admin` absents de `backend/` ; 9 mots de passe de test en clair (lignes 185 à 192) |
| Registre GHCR | GitHub | Images `smartqueue/*` taguées par SHA | `cd.yml` (`docker/login-action`, `docker/build-push-action`) |
| Cluster cible distant | hors poste (manifests `k8s/`) | Cible du déploiement de `cd.yml` | `k8s/` (hors périmètre de l'axe 4) ; accès par les secrets GitHub (non lus) |
| Cluster local kind `tiko` | poste de Hiba | Déployé à la main, sans pipeline | `k8s-local/apps.yaml` et `k8s-local/load.sh` (images `:dev` chargées dans kind) ; stack d'observabilité par `observability/Makefile` |

## 2. Flux

| Source → destination | Protocole | Contenu | Statut |
|---|---|---|---|
| Push / PR → workflow CI | événement GitHub | code | construit non vérifié par l'axe 4 (aucune exécution observée pendant la mission) |
| CI réussie → CD | `workflow_run` | déclenchement | construit non vérifié |
| CD `publish` → GHCR | HTTPS | images taguées par SHA | construit non vérifié |
| CD `deploy` → cluster distant | API Kubernetes (kubectl) | rollout des images | construit non vérifié |
| Scan d'image Trivy, validation kubeconform | GitLab CI seulement | vulnérabilités CRITICAL/HIGH, schémas des manifests | construit non vérifié (aucune exécution observée) |
| SAST, détection de secrets (gitleaks), SBOM, signature → rapports SARIF | aucun | | non construit |
| Rapports de sécurité → SIEM | aucun | | non construit |
| Logs, durée et statut des jobs → Alloy, Loki, Mimir | aucun | | non construit |
| Événements de rollout Kubernetes → Loki | aucun | | non construit (même manque que le diagramme 1) |
| Pipeline en échec → Alertmanager → Discord | aucun | | non construit |
| Test de fumée `/health` après déploiement | aucun | | non construit (il est fait en CI sur Compose, avant le déploiement) |

## 3. Écarts avec le diagramme d'origine

| Écart | Type |
|---|---|
| Déploiement par `helm upgrade` sur kind-tiko → `kubectl` vers le cluster distant (`k8s/`). En local, `apps.yaml` sans chart et sans pipeline | renommé / déplacé |
| Test de fumée après déploiement → test de fumée en CI sur Docker Compose, avant publication | déplacé |
| Trivy et kubeconform | présents dans GitLab CI seulement, absents de GitHub Actions |
| SAST, secrets, SBOM, SARIF, envoi au SIEM | absent |
| Deux systèmes de CI en parallèle (GitHub Actions et GitLab CI) | ajouté (lequel fait foi : question pour l'équipe) |
| Noms de services : `cd.yml` et `.gitlab-ci.yml` déploient `profile-notification-service` (absent ; le bon nom est `platform-service`) | erreur à signaler à l'équipe |
| Télémétrie du pipeline (logs, métriques, DORA), alerte « pipeline en échec » | absent |
| Épinglage des actions par SHA : seulement dans `ci.yml` ; `cd.yml` épingle par tag | partiel |
| Environnement GitHub `production` sur le job `deploy` | ajouté (protection possible par approbation, réglage GitHub non vérifié) |
| Permissions de token déclarées dans les deux workflows (`permissions:` au niveau du workflow et du job) | ajouté |

## 4. Où chaque élément est configuré

- **Déclencheurs** : bloc `on:` de chaque workflow (`push`, `pull_request` pour la CI ; `workflow_run` et `workflow_dispatch` pour la CD).
- **Droits du jeton GitHub** : blocs `permissions:` de `ci.yml` et `cd.yml`. Protection des branches, approbation de `production` et isolement des runners : réglages GitHub, hors dépôt, non vérifiés.
- **Images** : tags calculés dans l'étape `Prepare image tags` de `cd.yml`, poussés vers GHCR.
- **Options d'observabilité du pipeline (rien de construit, choix de Hiba)** : `docs/observabilite/cicd-etat-des-lieux.md`, options A (webhook Discord côté GitHub), B (exportateur vers Mimir), C (scans vers Wazuh).
- **Ce que l'axe 4 peut brancher quand l'axe 1 aura ajouté les scans** :
  - les SARIF dans l'onglet Security de GitHub ;
  - un résumé des vulnérabilités critiques envoyé à Loki (une étape `curl` vers un point d'entrée exposé, à décider) ;
  - les événements de rollout Kubernetes, via la collecte des événements proposée dans `ecarts-et-manques.md`.
