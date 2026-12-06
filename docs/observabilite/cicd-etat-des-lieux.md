# Observabilité du pipeline CI/CD : état des lieux (2026-12-04, lecture seule)

Ce pipeline appartient à Amine Faik. Rien n'y a été modifié.

## 1. Ce qui existe

Il y a **deux définitions de pipeline** dans le dépôt.

| Fichier | Déclencheur | Étapes | Contrôles de sécurité |
|---|---|---|---|
| `.github/workflows/ci.yml` (GitHub Actions) | chaque `push` et `pull_request` | `backend` : `mvn verify` sur api-gateway, queue-service, appointment-service, platform-service, tiko-context. `frontend` : `npm ci`, typecheck, tests, build. `stack` : `scripts/start.sh` (`.env` aux secrets aléatoires) puis `scripts/smoke.sh` (démarrage à vide, en-têtes forgés, inscription via la gateway) | Actions épinglées par SHA ; `permissions: contents: read`. **Aucun scan** |
| `.github/workflows/cd.yml` | fin de CI réussie sur `main` ou `develop`, ou lancement manuel | `publish` : build et push de 5 images vers GHCR (tags SHA, `latest`, `dev-SHA`). `deploy` (`main`, environnement `production`) : kubeconfig depuis un secret, Secret `registry-pull`, `kubectl set image` puis `rollout status` | Secrets lus depuis l'environnement GitHub. Actions **non épinglées** par SHA (`@v7`, `@v3`…). **Aucun scan d'image** |
| `.gitlab-ci.yml` (GitLab CI) | merge request et chaque branche | `test` : Maven et frontend. `build` : buildx, push sur `develop`/`main`. `scan` : **Trivy** (images, CRITICAL et HIGH, échec si trouvé), **kubeconform** (manifests `k8s/`), **kind-smoke** (cluster kind éphémère, `kubectl apply -k k8s/`). `deploy` : production manuelle | Trivy et kubeconform. **Pas de gitleaks**, pas de SAST, pas de SBOM, pas de signature d'image |

## 2. Constats à signaler à Amine (non corrigés)

- **Noms de services absents.**
  - `cd.yml` (déploiement) et `.gitlab-ci.yml` utilisent `profile-notification-service`, et `.gitlab-ci.yml` aussi `staff-admin`. Ni l'un ni l'autre n'existe dans `backend/`.
  - Le bon nom est `platform-service`.
  - Le déploiement `cd.yml` échouerait donc à la 4ᵉ image : `kubectl patch` sur un Deployment absent.
- **Mots de passe littéraux.** `.gitlab-ci.yml`, lignes 185 à 192 (job `kind-smoke`), fichier suivi par git : 9 mots de passe ou secrets passés en `--from-literal`. Ce sont des valeurs de test pour un cluster jetable, mais elles sont versionnées. Les valeurs ne sont pas reproduites ici.
- **Deux systèmes de CI en parallèle.** Lequel fait foi ? Seul GitLab scanne les images.

## 3. Ce qui existe pour l'observer : rien dans la stack

- Les résultats ne sont visibles que dans l'interface GitHub ou GitLab, plus les notifications par défaut de la plateforme (e-mail à l'auteur).
- Aucune métrique de pipeline dans Mimir, aucun log dans Loki, aucun résultat de scan dans Wazuh, aucune alerte Discord.
- **Contrainte d'architecture** : les runners GitHub et GitLab ne peuvent pas joindre le cluster kind local, qui n'a pas d'URL publique. Toute collecte doit donc **tirer** les données depuis le cluster (appels à l'API GitHub), sans attendre qu'elles soient poussées.

## 4. Options (rien n'est construit)

| # | Option | Ce qu'on obtient | Effort | Risque |
|---|---|---|---|---|
| A | **Alerte « pipeline rouge » par Discord, côté GitHub** : un webhook Discord dans les réglages du dépôt, sur l'événement `workflow_run` ; ou une notification GitHub native | Un message à chaque échec, en quelques minutes | Faible (réglage du dépôt, 15 min). Aucun code dans la stack | Faible. Demande les droits admin du dépôt, donc Amine ou le propriétaire. Pas d'historique dans Mimir ni de tableau de bord. Le webhook est un secret à créer par Hiba |
| B | **Métriques d'exécution vers Mimir** : un petit exportateur dans le cluster (par exemple un exportateur GitHub Actions open source) interroge l'API GitHub et expose durée, statut et nombre d'échecs par workflow. Alloy le découvre par annotation, comme les autres. Alerte Mimir `PipelineFailed`, puis Alertmanager et Discord | Historique, tableau de bord « CI/CD », alerte dans la même chaîne que le reste | Moyen (une demi-journée : image, Deployment, règle, panneau) | Moyen. Il faut un jeton GitHub en lecture seule (Secret Kubernetes, créé par Hiba). Limites de débit de l'API. Image tierce à épingler et à scanner. Ne couvre pas GitLab |
| C | **Résultats de scan vers Wazuh** (et logs de job vers Loki) : le pipeline produit le rapport Trivy en JSON comme artefact, un job du cluster le récupère par l'API, et Wazuh le décode avec des règles par sévérité | Les vulnérabilités CRITICAL et HIGH deviennent des événements SIEM, corrélables avec Falco | Élevé (1 à 2 jours) | Élevé. **Modifie le pipeline d'Amine** (sortie JSON, artefacts). Décodeur Wazuh à écrire. Aujourd'hui, seul GitLab scanne |

**Ordre conseillé si Hiba choisit** : A tout de suite (sans code, réversible), puis B si un historique est voulu. C seulement avec Amine, une fois qu'un seul système de CI est retenu.
