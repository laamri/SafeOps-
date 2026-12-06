# Flux CI/CD : GitHub Actions et GitLab CI tels qu'ils existent (état au 2026-12-04, 20:45)

Texte seulement, pas de dessin. Ce tableau sert de base pour redessiner le diagramme 3. Le pipeline relève de l'axe 1 ; rien n'a été modifié.

**Source.** Lecture de `.github/workflows/ci.yml`, `.github/workflows/cd.yml` et `.gitlab-ci.yml`, refaite en passe 20:45 avec masquage des noms de secrets et des URL.

**Limite de la colonne « Vérifié comment ».** « Lu dans le fichier » veut dire que le flux est **écrit** dans le pipeline. **Aucune exécution réelle n'a été observée** : historiques GitHub et GitLab non consultés. Tous ces flux sont donc « non vérifié » en réel.

**Colonne « Où ».**
- Aucun de ces flux ne touche le cluster local kind `tiko`, ni les conteneurs Wazuh.
- Le déploiement vise un cluster distant (manifests `k8s/`).
- Le `kind-smoke` de GitLab crée son propre cluster kind éphémère dans le runner.

## 1. GitHub Actions

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| Push ou pull request | workflow `CI` (`ci.yml`, runners `ubuntu-latest`) | code | événement GitHub (`on: push`, `pull_request`) | GitHub | lu dans le fichier ; non vérifié en réel |
| Workflow `CI` | Docker Compose dans le runner | démarrage de la pile et test de fumée | local au runner | runner GitHub | lu dans le fichier ; non vérifié en réel |
| `CI` terminé sur `main` | workflow `CD` (`cd.yml`) | déclenchement | `workflow_run` (`workflows: ["CI"]`, `types: [completed]`, branche `main`) ; aussi `workflow_dispatch` | GitHub | lu dans le fichier ; non vérifié en réel |
| `CD`, job `publish` | GHCR (`ghcr.io`) | images taguées par SHA | HTTPS:443 (connexion par secret GitHub, nom masqué) | runner → registre | lu dans le fichier ; non vérifié en réel |
| `CD`, job `deploy` (environnement `production`) | cluster distant | Secret de pull `registry-pull`, `kubectl patch` des déploiements du namespace `tiko` | API Kubernetes HTTPS (kubeconfig fourni par secret d'environnement, nom masqué) | runner → cluster distant | lu dans le fichier ; non vérifié en réel |
| Cluster distant | GHCR | pull des images | HTTPS:443 | cluster distant → registre | lu dans le fichier ; non vérifié en réel |

## 2. GitLab CI

| Source | Destination | Ce qui circule | Protocole:port | Où | Vérifié comment |
|---|---|---|---|---|---|
| Pipeline (stages `test`, `build`, `scan`, `deploy`) | jobs `backend-test`, `frontend-test` | code | runner GitLab | GitLab | lu dans le fichier ; non vérifié en réel |
| Job `container-build` | registre GitLab (`$CI_REGISTRY`) | images `:<sha>`, `:dev-<sha>`, `:latest` | HTTPS:443 (`docker login` par variables CI) | runner → registre | lu dans le fichier ; non vérifié en réel |
| Job `container-scan` | résultat du job | vulnérabilités CRITICAL et HIGH (Trivy 0.57.1, échec si trouvées) | local au runner | runner GitLab | lu dans le fichier ; non vérifié en réel |
| Job `kubeconform` | résultat du job | validation des schémas de `k8s/` | local au runner | runner GitLab | lu dans le fichier ; non vérifié en réel |
| Job `kind-smoke` | cluster kind éphémère `tiko` du runner | `kubectl apply -k k8s/`, attente des pods | local au runner | runner GitLab (pas le kind de Hiba) | lu dans le fichier ; non vérifié en réel |
| Job `deploy-production` (stage `deploy`) | cluster de production | déploiement (`bitnami/kubectl:1.32`) | API Kubernetes | runner → cluster distant | lu dans le fichier ; non vérifié en réel |

## 3. Ce qui n'est pas relié à l'observabilité ni au SIEM

| Source | Destination prévue | Ce qui circulerait | Statut |
|---|---|---|---|
| Logs, durée et statut des jobs (GitHub et GitLab) | Alloy → Loki, Mimir | télémétrie du pipeline, indicateurs DORA | non construit |
| Pipeline en échec | Alertmanager → Discord | alerte | non construit |
| Rapports Trivy et kubeconform (GitLab) | Wazuh ou Loki | vulnérabilités | non construit (les résultats restent dans le job) |
| SAST, détection de secrets, SBOM, SARIF | onglet Security de GitHub, SIEM | rapports | non construit (aucun de ces scans n'existe) |
| Déploiement sur le cluster local kind `tiko` | | | aucun pipeline : `k8s-local/load.sh` et `apps.yaml` à la main, stack par `observability/Makefile` |
| Rollout sur le cluster distant | Loki (événements Kubernetes) | événements de rollout | non construit (même manque que `flux-observabilite.md`) |

Options pour relier le pipeline (rien de construit, choix de Hiba) : `docs/observabilite/cicd-etat-des-lieux.md`, options A, B et C. Quel système de CI fait foi : question pour l'équipe.
