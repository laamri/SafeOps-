# A5-4 — Benchmark CIS Kubernetes

## Résultat local

Validation locale du périmètre demandé terminée le **11 décembre 2026**, branche
`axe5-sayf`, cluster `kind-tiko-security-lab`, Kubernetes `v1.35.8`.
Les cinq recommandations ciblées passent après correction. Les écarts hors
périmètre restent ouverts : il ne s'agit pas d'une certification CIS complète.

| Nœud | PASS avant | FAIL avant | WARN avant | PASS après | FAIL après | WARN après |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Control plane | 63 | 12 | 56 | 68 | 7 | 56 |
| Worker 1 | 17 | 2 | 6 | 19 | 0 | 6 |
| Worker 2 | 17 | 2 | 6 | 19 | 0 | 6 |
| **Total** | **97** | **16** | **68** | **106** | **7** | **68** |

181 occurrences de résultats, 0 INFO individuels, 9 occurrences FAIL devenues
PASS, sans autre changement de statut. Les rubriques `[INFO]` sont des titres,
pas des contrôles INFO. Les répétitions par nœud et les périmètres différents
interdisent d'interpréter ce total comme un score officiel de conformité.

Preuve partageable : [validation finale](validation/A5-4-final-2026-12-11.txt).
Les preuves historiques restent disponibles : [baseline](validation/A5-4-2026-12-11.txt)
et [permissions kubelet](validation/A5-4-kubelet-permissions-2026-12-11.txt).

## Vérification du benchmark et conservation de la baseline

Image immuable, identique avant/après :

```text
aquasec/kube-bench@sha256:6ec44f70a156bc2b622a421c6848b280bfd514fd28ae198d8e78ea1c943984ea
```

Version : `v0.17.0`. Paramètres, identiques aux Pods de baseline archivés :

| Nœud | Arguments de kube-bench |
| --- | --- |
| Control plane | `run --benchmark cis-2.0 --targets master,controlplane,etcd,node,policies` |
| Workers | `run --benchmark cis-2.0 --targets node` |

Un diagnostic de cette image avec `--check 4.1.1 -v 1` confirme les lignes
`Benchmark version: "cis-2.0"`, `Using config file: cfg/cis-2.0/config.yaml`
et `Using test file: cfg/cis-2.0/node.yaml`, malgré le même avertissement de
détection automatique. C'est un diagnostic de sélection, pas une nouvelle
baseline ni un résultat ajouté à la comparaison. Les empreintes des fichiers
du profil correspondent à celles enregistrées lors de la baseline.

La [sélection du benchmark](https://github.com/aquasecurity/kube-bench/blob/v0.17.0/cmd/common.go)
utilise le benchmark explicite ; `--version` et `--benchmark` ne doivent pas
être combinés. Les [cibles exécutées](https://github.com/aquasecurity/kube-bench/blob/v0.17.0/cmd/run.go)
proviennent de ce répertoire de profil. Il n'était donc pas nécessaire de
modifier les arguments ou de refaire la baseline. Le numéro réel du serveur
a été vérifié séparément, sans donner de token API aux Jobs.

Les rapports originaux `evidence/kube-bench/*-before.txt` sont conservés,
avec vérification de leurs SHA-256 avant la comparaison. Les résultats après
durcissement sont dans `evidence/kube-bench/after-20261211170547/` :

- `control-plane-after.txt`, `worker1-after.txt`, `worker2-after.txt` : logs bruts ;
- `comparison.json` : totaux, transitions et écarts résiduels ;
- `functional-tests.json` : santé et statuts HTTP, sans token ni corps métier ;
- `*-job.json`, `audit-pods.json`, `*-final-job.json`, `cleanup.json` : exécution et nettoyage.

`profile-selection-diagnostic.txt` et `profile-selection-hashes.txt` sont
dans `evidence/kube-bench/`. Ces preuves volumineuses restent hors Git.

## Script reproductible et périmètre des changements

Depuis la racine du dépôt, Windows PowerShell, Docker et kubectl disponibles,
Python 3.9+ avec PyYAML installé (`python -m pip install PyYAML` si nécessaire) :

```powershell
# Simulation par défaut : lecture seule, aucune sauvegarde ou mutation du cluster.
.\security-lab\hardening\harden-kind.ps1 -Mode Plan

# Application explicite, nœuds et composants traités progressivement.
.\security-lab\hardening\harden-kind.ps1 -Mode Apply

# Nouvelle exécution des audits et tests, dans un nouveau dossier de preuves.
python .\security-lab\hardening\validate_kind.py
```

Le script PowerShell appelle `harden_kind.py`. Le validateur compare ses
arguments avec les Pods de baseline archivés ; il suppose donc les preuves
locales de baseline présentes. Il utilise le namespace `security-audit` déjà
créé pendant cette baseline. Une nouvelle machine doit d'abord réaliser sa
propre baseline. Aucun accès à un autre cluster n'est prévu.

Les préconditions vérifient la branche, le contexte explicitement transmis,
les trois nœuds attendus et leurs provider IDs, la version Kubernetes, les
labels/IDs des conteneurs Docker kind, le kubelet réellement exécuté sous root,
les chemins résolus sans symlink, les propriétaires et modes des fichiers.
Le contexte courant de kubectl est resté `kind-pfs-scrum30` ; toutes les
commandes Kubernetes sélectionnent explicitement `kind-tiko-security-lab`.

| Contrôles | Correction réalisée | Vérification après |
| --- | --- | --- |
| 4.1.1, trois nœuds | `10-kubeadm.conf` à `0600 root:root` | PASS sur les trois nœuds |
| 4.1.9, trois nœuds | `/var/lib/kubelet/config.yaml` à `0600 root:root` | PASS sur les trois nœuds |
| 1.4.1 | `--profiling=false` dans le Static Pod scheduler | PASS ; nouveau conteneur réellement exécuté |
| 1.3.2 | Même argument pour le controller manager | PASS ; nouveau conteneur réellement exécuté |
| 1.2.15 | Même argument pour l'API server | PASS ; nouveau conteneur réellement exécuté |

Les permissions étaient déjà corrigées lors de la phase précédente ; leur
réapplication était idempotente. Contenu et propriétaire des fichiers kubelet
inchangés, aucun redémarrage kubelet. L'unité principale, `11-kind.conf` et les
répertoires parents sont restés inchangés.

L'édition des Static Pods préserve le texte existant, et une comparaison YAML
vérifie que seul l'argument de profiling change. L'écriture passe par un fichier
temporaire hors du répertoire surveillé puis un renommage atomique. Aucun
fichier de sauvegarde n'est placé dans `/etc/kubernetes/manifests/`, conformément
au [fonctionnement des Static Pods](https://kubernetes.io/docs/tasks/configure-pod-container/static-pod/).

Ordre réel : scheduler, controller manager, API server. Chaque étape a vérifié
le nouvel ID de conteneur CRI, l'argument réellement exécuté, le Pod miroir Ready,
`/readyz`, puis la santé et l'absence de modification de Tiko. Le redémarrage de
l'API server a entraîné une indisponibilité transitoire et un refus 403 pendant
son initialisation ; les accès administrateur ont été rétablis sans changement
RBAC avant de poursuivre. Aucun rollback n'a été nécessaire.

## Sauvegarde et rollback indépendant de l'API

Les neuf fichiers concernés sont sauvegardés avec leur contenu original, mode,
empreinte et identité du conteneur, hors dépôt :

```text
%USERPROFILE%\devsecops-private-backups\A5-4\20261211T170330Z\
```

Les ACL de ce dossier sont limitées à l'utilisateur Windows courant et SYSTEM.
Ne pas copier ce dossier dans Git : il contient des configurations du nœud.
`backup.json` décrit les originaux et les étapes réalisées.

```powershell
.\security-lab\hardening\harden-kind.ps1 -Mode Rollback `
  -BackupDirectory "$env:USERPROFILE\devsecops-private-backups\A5-4\20261211T170330Z"
```

Le rollback n'appelle pas kubectl : Docker vérifie les IDs des nœuds, les hashes
des sauvegardes et l'absence de changements concurrents avant de restaurer les
octets/modes originaux. Il ne redémarre pas Docker ni le kubelet ; le kubelet
réconcilie les Static Pods restaurés. Après restauration, vérifier leur retour
via CRI puis l'API dès qu'elle est disponible. En cas d'échec pendant Apply,
le script s'arrête et déclenche ce rollback.

Cette sauvegarde correspond au début de la phase profiling : les modes kubelet
étaient déjà `600`. Le retour historique à `644` est décrit dans la preuve de
la phase permissions. Les modifications directes ne constituent pas un nouvel
outil de provisionnement : recréer kind nécessite de refaire baseline/Apply.

Sept tests hors ligne couvrent les modifications YAML autorisées, leur
idempotence, les options ambiguës, le mauvais composant, les sauvegardes
corrompues, les nœuds remplacés et la restauration sans API. Le rollback a été
testé avec des doubles hors ligne ; aucune panne réelle de l'API n'a été
provoquée pour un exercice de reprise.

## Tests fonctionnels après durcissement

- Trois nœuds Ready, sept Pods applicatifs Ready, bootstrap terminé.
- Gateway, queue, appointment et ancien profile-notification : `UP`.
- Frontend `/` : HTTP 200.
- Sans token : quatre routes renvoient HTTP 401 (`/api/establishments`,
  `/api/tickets/me`, `/api/appointments/me`, `/api/notifications`).
- Avec token Keycloak `client_credentials` : HTTP 200 sur establishments,
  appointments/me et notifications. Secret client et token restent en mémoire
  et sont transmis par stdin ; seuls les statuts sont enregistrés.
- Deux PVC Bound avec leurs mêmes UIDs ; deux SealedSecrets Synced.
- UIDs/restarts des Pods applicatifs et hashes des specs applicatives inchangés.

Les trois Jobs temporaires sont supprimés après sauvegarde des rapports et des
identités. Le namespace vide reste présent. Aucun manifeste applicatif ou
Kustomize commun, identifiant applicatif, certificat ou configuration etcd
n'a été modifié. Aucun accès Minikube/AWS, push, merge ou rebase.

## Écarts résiduels et revue manuelle

| Contrôles encore FAIL | Écart et justification du report |
| --- | --- |
| 1.2.16–1.2.19 | Audit API server : chemin, rétention, nombre et taille des fichiers non configurés. Hors périmètre de cette phase courte ; préparer ensemble politique Metadata, stockage persistant, rotation et protection contre la collecte de corps de Secrets. |
| 1.1.12 | Données etcd appartenant à `root:root`, mode `0700`, au lieu d'un compte etcd dédié. Ne pas changer le propriétaire sans adapter et tester l'identité réelle d'etcd ; risque d'indisponibilité. |
| 1.2.5 | CA pour les connexions API server → kubelet absente. Nécessite de revoir la chaîne de confiance des certificats serving kubelet ; aucun certificat modifié. |
| 1.2.30 | Extension de durée des tokens ServiceAccount non désactivée. Examiner renouvellement et dépendances des contrôleurs avant de changer ce comportement. |

Les sept échecs sont signalés, pas acceptés automatiquement. Un cluster partagé
ou de production doit avoir un propriétaire et une décision de risque pour
chaque écart ; le caractère temporaire de kind n'est pas une preuve de sécurité.

Les 68 WARN restent bruts et inchangés. Revue documentaire partielle :

| Contrôles | Preuves réutilisables | Limite |
| --- | --- | --- |
| 5.1.1–5.1.4, 5.1.7–5.1.13 | [RBAC A3-4](rbac.md), [84 contrôles locaux](validation/A3-4-2026-12-09.txt) | Portée Tiko et groupes humains simulés ; bindings administrateur `system:masters`/`kubeadm:cluster-admins` encore présents. Ne démontre pas un moindre privilège global. |
| 5.1.5–5.1.6 | Huit identités dédiées dans le lab ; montage automatique désactivé ; absence de token dans les conteneurs applicatifs vérifiée en A3-4 | Les composants système et Sealed Secrets ont leurs propres besoins API. Mapping réel des groupes humains et EKS non validés. |
| 5.4.1–5.4.2, 1.2.27–1.2.28 | [Sealed Secrets A3-8](secrets.md), [preuve d'adoption](validation/A3-8-2026-12-09.txt) | Chiffrement Git et adoption identique des 15 valeurs ; ne prouve ni chiffrement d'etcd au repos, ni stockage externe, ni utilisation de fichiers au lieu de variables d'environnement. |
| 5.2.*, 5.3.*, 5.5.*, 5.6.* | Manifests et preuves applicatives comme point de départ | Admission, enforcement réseau, provenance d'images et portée cluster restent à examiner ; aucun WARN converti artificiellement en PASS. |

La validation porte sur le déploiement historique du lab, antérieur à la nouvelle
architecture fusionnée. Elle ne couvre pas une connexion navigateur humaine,
les écritures métier, une charge prolongée ou une certification exhaustive.

## Adaptation future à Amazon EKS

Le [CIS Amazon EKS Benchmark](https://docs.aws.amazon.com/eks/latest/userguide/configuration-vulnerability-analysis.html)
adapte le périmètre au service managé : configuration de logs du control plane,
nœuds EC2, politiques et services managés. Les totaux kind ne se transfèrent pas
à EKS. Confirmer d'abord Kubernetes, mode de calcul (EC2 autogéré, managed node
group, Fargate ou Auto Mode), OS/AMI (par exemple AL2023 ou Bottlerocket), droits
d'audit et profil EKS compatible avec la version de kube-bench retenue. Aucun
numéro de profil EKS ni script opérationnel n'est imposé ici.

Selon le [modèle de responsabilité partagée AWS](https://docs.aws.amazon.com/eks/latest/best-practices/security.html),
AWS gère le control plane et etcd. Le client conserve les responsabilités IAM,
RBAC, workloads, réseau et configuration du service. Il faut donc examiner la
configuration des logs EKS et leur rétention, plutôt que modifier des manifests
Static Pods du control plane managé.

Pour les nœuds EC2, adapter les contrôles aux chemins/identités de l'AMI et
intégrer les corrections au cycle de remplacement/provisionnement des nœuds.
Avec des managed node groups, le client doit notamment déclencher les mises à
jour des AMI ; avec Fargate, AWS assure davantage de responsabilités sur l'OS
et le runtime. Des Jobs hostPID/hostPath conçus pour kind ne sont pas une
procédure Fargate. Le partage exact doit être confirmé avant toute automatisation.

Cette section est documentaire : aucun appel AWS ni script EKS exécutable n'a
été créé. La validation de l'environnement cible reste un travail distinct.
