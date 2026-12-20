# A5-1 — Modèle de menaces STRIDE — Tiko / SmartQueue

**Statut :** analyse initiale à valider avec l'équipe. **Périmètre :** application, chaîne CI/CD, infrastructure Kubernetes et cible AWS/GitOps. Les contrôles déclarés ne sont pas considérés comme validés sans preuve de test.

## 1. Sources et périmètre

- Guide Axe 5, pages 3–4 et 14–17 : exigences STRIDE et validation.
- Extraits des manifests `k8s/` : gateway, queue, appointment, profile-notification, frontend, Keycloak, PostgreSQL, Ingress et NetworkPolicies.
- Workflows `.github/workflows/ci.yml` et `cd.yml` fournis.
- Laboratoire `kind-tiko-security-lab` : Kubernetes 1.35.8, un control plane, deux workers Ready, namespace `tiko`. Les preuves initiales sont à conserver dans `evidence/`.

L'état actuel utilise GHCR et un déploiement direct par kubectl. La cible du projet utilise ECR, EKS et Argo CD. Les configurations AWS, GitOps, code applicatif complet, scripts d'initialisation DB, configuration Nginx, bootstrap Keycloak et valeurs des secrets n'ont pas été audités ici. Les données du laboratoire doivent être synthétiques.

## 2. Architecture et flux

```mermaid
flowchart TD
  DEV[Développeurs] --> GIT[GitHub : code et workflows]
  GIT --> CI[CI : tests, Gitleaks, Hadolint, Trivy, Kubeconform]
  CI --> CD[CD : build et publication]
  CD --> GHCR[GHCR : registre actuel]
  CD --> ECR[ECR : cible]
  CD --> GITOPS[Dépôt GitOps : cible]
  GITOPS --> ARGO[Argo CD : cible]
  subgraph CL[Cluster Kubernetes - namespace tiko]
    ING[Ingress nginx] --> FE[Frontend 8080]
    ING --> KC[Keycloak 8080]
    FE --> GW[API Gateway 8888]
    GW --> KC
    GW --> Q[Queue 8081]
    GW --> A[Appointment 8082]
    GW --> P[Profile Notification 8083]
    Q --> DB[(PostgreSQL 5432)]
    A --> DB
    P --> DB
    SEC[Secret tiko-secrets] -. références .-> GW
    SEC -. références .-> DB
    SEC -. références .-> KC
    SEC -. références .-> Q
    SEC -. références .-> A
    SEC -. références .-> P
  end
  USER[Utilisateur navigateur] --> ING
  CD -. déploiement direct actuel .-> CL
  GHCR -. images .-> CL
  ECR -. images cible .-> CL
  ARGO -. synchronisation cible .-> CL
```

Flux applicatifs déduits des Services, des références JDBC et des NetworkPolicies ; le proxy frontend et les flux JWT restent à confirmer dans le code. Le diagramme combine volontairement état actuel et cible, explicitement étiquetés. Le cluster kind ne prouve pas l'état EKS.

### Frontières de confiance

| Frontière | Actifs / données | Exigence |
|---|---|---|
| Internet → Ingress / Keycloak | Identifiants, jetons, requêtes | TLS, validation d'identité, contrôle d'accès |
| Frontend → Gateway → services | JWT, identité et opérations métier | Vérification JWT et autorisation par ressource |
| Services → PostgreSQL | Données métier et comptes DB | Moindre privilège et segmentation |
| Git → CI/CD → registre | Code, artefacts, jetons CI | Intégrité, scans, identité de build |
| Registre / GitOps → Kubernetes | Images et manifests | Digest, signature, admission, revue |
| Kubernetes API / AWS | Secrets, droits, configuration | RBAC, IAM, audit, chiffrement |

## 3. Registre STRIDE (20 scénarios)

S = usurpation ; T = altération ; R = répudiation ; I = divulgation ; D = déni de service ; E = élévation de privilèges. Priorités initiales qualitatives (H haute, M moyenne), à confirmer en équipe. État : C = configuré dans les extraits, P = partiel, A = attendu / non observé. Aucun état ne signifie test réussi.

| ID | Composant | STRIDE | Scénario | Priorité | Contrôle / axe | État | Test et preuve attendue |
|---|---|---|---|---|---|---|---|
| R01 | Git / CI | I | Secret ajouté à un commit | H | Gitleaks A1-2 | C | Faux secret isolé détecté ; lien CI rouge |
| R02 | CI/CD | T | Action tierce modifiée via tag mutable | H | Épinglage SHA A1-7 | P | Revue des actions CI et CD ; liste des références |
| R03 | Code applicatif | T | Entrée non validée altère une donnée | H | Semgrep prévu, tests métier A1 | A | Test contrôlé et rapport SAST ; tests d'autorisation |
| R04 | Dépendances | E | Bibliothèque vulnérable permet des droits indus | H | Trivy fs/image A1, SBOM A5-2 | P | Rapports Trivy et SBOM CycloneDX par image |
| R05 | CI/CD | T | Image reconstruite ou publication manuelle sans contrôle équivalent | H | Promotion du digest testé, garde CI, A1/A5-3 | P | Comparer digests scan/push et refuser publication non validée |
| R06 | Registre | T | Tag remplacé par une autre image | H | Immutabilité ECR A2-5, digest et Cosign A5-3 | A | Tentative de remplacement refusée ; vérification digest |
| R07 | Admission Kubernetes | S | Image issue d'un producteur non approuvé | H | Cosign A5-3, Kyverno A3-7 | A | Image signée admise, non signée refusée |
| R08 | AWS IAM | E | Workflow non autorisé obtient le rôle AWS | H | OIDC avec trust policy restrictive A2-4 | A | Refus depuis une ref non autorisée ; logs expurgés |
| R09 | AWS | R | Modification cloud non attribuable | M | CloudTrail A2-6 | A | Événement de test avec acteur et action |
| R10 | GitOps | T | Modification manuelle d'un Deployment | H | Argo CD selfHeal A3 | A | Dérive contrôlée puis réconciliation ; captures |
| R11 | Kubernetes API | E | Pod utilise un compte trop privilégié | H | ServiceAccounts/RBAC A3-4 | A | can-i secrets et accès inter-namespace = no ; contrôle positif pertinent |
| R12 | GitOps / Secrets | I | Mot de passe lisible dans le dépôt | H | Sealed Secrets A3-8, Gitleaks | P | SealedSecret chiffré, Secret créé, scan Git ; sauvegarde clé hors Git |
| R13 | Pods | E | Conteneur root ou privilégié augmente ses droits | H | SecurityContext existant, Pod Security/Kyverno A3 | P | Admission refuse un pod non conforme ; traiter init PostgreSQL root séparément |
| R14 | Réseau interne | I | Pod non autorisé accède à PostgreSQL ou aux services | H | NetworkPolicies A2 | P | Tests autorisés/interdits avec CNI compatible ; logs |
| R15 | Keycloak / Gateway | S | Jeton invalide ou identité falsifiée acceptée | H | Keycloak/JWT et tests d'autorisation | P | JWT invalide, expiré ou audience incorrecte refusé ; résultat HTTP |
| R16 | Ingress / Keycloak | I | Trafic HTTP expose identifiants ou jetons | H | TLS cible, configuration Keycloak production, ZAP A5-11 | A | Vérifier HTTPS, redirection et rapport ZAP ; ne pas utiliser de vrais comptes |
| R17 | PostgreSQL | E | Compte métier accède aux données d'un autre service | H | Comptes DB distincts référencés, grants minimaux | P | Requête autorisée dans DB propre et refus dans autre DB ; logs expurgés |
| R18 | Services | D | Surcharge ou panne rend le service indisponible | M | Limites/probes existantes, alertes A4-4 | P | Test de panne contrôlé, alerte et récupération |
| R19 | Runtime | E | Activité anormale dans un conteneur non détectée | H | Falco, alertes et runbook A4 | A | Événement de test approuvé, alerte, journal et confinement |
| R20 | Nœuds Kubernetes | E | Configuration kubelet ou hôte non conforme | H | CIS kube-bench A5-4 | A | Rapports avant/après, corrections et écarts justifiés |

## 4. Écarts et décisions à valider

- `kind-smoke` ne dépend pas du job `docker` : le smoke test peut démarrer même si un scan image échoue ; le résultat global CI reste néanmoins distinct. CD automatique exige une conclusion CI réussie, mais le déclenchement manuel possède un chemin différent.
- CD reconstruit les images. Le digest effectivement publié doit être scanné et signé ; la signature seule ne prouve pas l'absence de vulnérabilités. Les actions CD utilisent des tags de version, contrairement à la plupart des actions CI.
- La variable REF de publication reçoit un nom de branche court dans les cas usuels, mais le script compare à `refs/heads/main` et `refs/heads/develop`. Vérifier la génération des tags. Le déploiement utilise `github.sha`, qui peut différer de `workflow_run.head_sha` ; aligner la source du digest entre publication et déploiement.
- Les manifests utilisent des tags locaux, et les images tierces PostgreSQL/Keycloak ne sont pas épinglées par digest. Prévoir une politique de confiance adaptée aux images tierces, sans bloquer les workloads légitimes.
- NetworkPolicies : règles ingress ciblées, pas de default-deny global ni egress observé. Tester l'application réelle par le CNI ; ne pas assimiler création d'une NetworkPolicy à son application effective.
- Le conteneur d'initialisation PostgreSQL s'exécute en root avec CHOWN ; discuter d'une solution de stockage compatible avec le profil Restricted, ou documenter une exception minimale et temporaire approuvée.
- Keycloak `start-dev` et Ingress sans TLS sont des configurations locales ; ne pas les promouvoir telles quelles en production.
- La politique Trivy actuelle bloque HIGH et CRITICAL même sans correctif (`ignore-unfixed: false`). La politique A5-6 devra être alignée avec Mohamed, pas supposée déjà appliquée.
- Le workflow smoke crée des identifiants de test éphémères et exclut `secret.yaml` de son bundle. Ne pas migrer des valeurs réelles dans Git ; le contenu du fichier n'a pas été inspecté.

## 5. Plan de validation et acceptation

Pour chaque risque, enregistrer dans `docs/validation.md` : ID, propriétaire, contexte/cluster, date, commit ou digest, commande ou lien CI, résultat réel (OK/partiel/non fait), preuve et écart résiduel. N'accepter un risque qu'après décision documentée du responsable et avec une justification, une échéance et si possible une mesure compensatoire.

Preuves prévues : `evidence/A3-4-rbac-tests.txt`, `evidence/A5-3-cosign-verify.txt`, SBOM par image, rapports kube-bench et ZAP avant/après, liens CI et alertes. Ne pas enregistrer de tokens, mots de passe ni clés privées. Les preuves des axes 1–4 doivent être obtenues de leurs responsables.

Prochaine étape : A3-4 — comptes de service dédiés, désactivation du montage automatique des jetons pour les workloads qui n'en ont pas besoin, tests RBAC positifs et négatifs sur le cluster kind, puis PR GitOps et revalidation EKS.
