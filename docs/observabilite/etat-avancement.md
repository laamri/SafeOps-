# État d'avancement : mission complète axe 4 (démarrée le 2026-12-03, vers 16:50)

Ce fichier sert à reprendre le travail dans une nouvelle session. Le détail de chaque tâche est dans `journal-claude-code.md`.
Sauvegardes hors du dépôt : `C:\Users\hiba\AppData\Local\Temp\claude\s\670588313109\scratchpad\backups\mission-axe4\`.

Ordre réel : a (transport puis règles), puis b, c, d. Ordre initialement retenu, choisi par prudence : les tâches courtes passent d'abord, pour ne pas les perdre si la session s'arrête. L'ordre est donc b, c, d, e, puis a (SIEM), puis les phases 3 et 4.

| Étape | État | Note |
|---|---|---|
| Phase 1 : inventaire | fait | `schemas/inventaire.md` |
| b. Alertes Mimir complémentaires | fait | `charts/mimir/rules/services-et-securite.yaml` (11 règles), mimir révision 5 ; scrape par annotation dans alloy-cluster révision 4 |
| c. Tableaux de bord sécurité et services | fait | `securite-soc`, `services-red`, `sante-stack` ; correctif Loki de `plateforme-vue-ensemble` |
| d. Santé de la chaîne de sécurité | fait | 4 alertes Mimir + `scripts/siem-chain-check.sh` (vérifié OK et en échec) |
| e. Mot de passe admin Grafana | fait | admin/admin refusé ; Secret et base Grafana changés |
| a. SIEM : décodeurs, règles, transport des logs Keycloak et gateway | fait | alloy-node révision 6 (syslog RFC5424) ; 19 règles ; UC1, UC2, UC3, UC6 vérifiés en réel ; voir `siem/README.md` |
| f. Autres manques réalisables | fait | correctif Loki ; événements Kubernetes proposés (diff dans `schemas/ecarts-et-manques.md`) |
| Phase 3 : 3 comptes rendus et `ecarts-et-manques.md` | fait | `schemas/diagramme-*-etat-reel.md` |
| Phase 4 : vérification et recette dans `recette-obs` | fait | pods, gateway, realm, Postgres OK ; recettes Falco→Wazuh, gateway (log, trace, métrique), crashloop→Discord (règle `PodCrashLooping` ajoutée) ; `recette-obs` supprimé |

## Reste ouvert (mission terminée le 2026-12-03 vers 18:06)

Voir `schemas/ecarts-et-manques.md` : décisions sur les seuils, demandes à l'équipe (logs 401/403 avec IP), inhibition PodNotReady par PodCrashLooping, événements Kubernetes au prochain upgrade d'alloy-cluster, propositions pour `wazuh-docker/`. Rien n'est commité.

## Dernière passe (2026-12-03, à partir de 18:10)

| Tâche | État | Note |
|---|---|---|
| T1 Santé SIEM sans Discord | fait | script sans /test, règle 100113 élargie ; vérifié par compteurs |
| T2 UC4 et UC5 | fait | les deux partiels ; 100108, 100109, 100110 vérifiés en réel ; manques listés au journal |
| T3 | Inhibition CrashLoop + URL externes | déployé ; inhibition observée (cibles `suppressed`) ; « 1 seul message » **non vérifié** (2 messages, cause non établie) ; URL externes posées, lien Source cassé (pas de /graph) | refaire le test après remise en route ; supprimer `recette-obs` |
| T4 Recherche de secrets | fait | 2 points pour Hiba : k8s/secret.yaml suivi (non lu), mot de passe littéral dans queue-service ; .gitignore à compléter |
| T5 Plan de commit | fait | `plan-de-commit.md` (7 commits, exclusions) |

## Passe de finition (2026-12-04)

| Tâche | État | Vérifié comment | Reste à décider |
|---|---|---|---|
| 0 État après redémarrage | fait | tous les pods Running/Ready à 17:37 ; Wazuh OK ; chaîne SIEM OK | — |
| 1 Nettoyage `recette-obs` | fait | `kubectl get ns` → NotFound | — |
| 2 Inhibition | fait | 1 seul message Discord pour un pod en crash (compteur Alertmanager, 18:26:44-18:26:54) ; cause des 3 messages démontrée (signal CrashLoopBackOff tardif) | seuil de 3 redémarrages en 5 min ; `send_resolved` ; message « résolu » **non vérifié** ; suppression d'`inhib-test2` **non vérifiée** (cluster arrêté) |
| 3 Faux positif Falco (Wazuh) | fait | 0 événement et 0 envoi Discord après redémarrage du manager ; vrai cas `cat /etc/shadow` toujours détecté (Falco, Discord, Wazuh 100103) | — |
| 4 UC4, UC5, ptrace | fait | réels : pod privilégié → 100114 ; écriture `/etc/passwd` → 100115 ; `PTRACE_ATTACH` → 100111 (Falco, Discord, Wazuh) | `tiko_platform_namespaces` ; audit Kubernetes ; agent Wazuh pour le vrai FIM |
| 5 Hygiène du dépôt | fait | `.gitignore` (7 motifs, aucun fichier suivi touché) ; `k8s/secret.yaml` = placeholders ; `local_rules.xml` en LF, logtest des 15 règles Falco OK | `*.zip`, `*secret*.yaml` ; historique git de `k8s/secret.yaml` **non vérifié** |
| 6 CI/CD | état des lieux | lecture de `ci.yml`, `cd.yml`, `.gitlab-ci.yml` | option A, B ou C ; quelle CI fait foi (Amine) |

## Passe de clôture (2026-12-04, 20:27 → 20:45)

| Tâche | État | Vérifié comment | Non vérifié / reste à décider |
|---|---|---|---|
| 0 État de départ et de fin | fait | `.vhdx` 135,98 Go et `C:` 378,89 → 378,87 Go libres ; pods et Wazuh relevés | **RabbitMQ en CrashLoopBackOff** (`.erlang.cookie: eacces`) ; **Grafana 1/2** (`/api/health` en 8,9 s) ; non corrigés |
| 1 Cause de l'arrêt de Docker | fait (cause non établie) | arrêt du backend à **18:38:51** (`exit status 1`), 30 s après la fermeture de l'interface (18:38:21) ; VM coupée à 18:40:09 ; veille seulement à 18:52:17 | origine de la fermeture inconnue ; journaux de la VM perdus par rotation |
| 2 Nettoyage `inhib-test2` | fait | `kubectl get ns` → absent | — |
| 3 `send_resolved` | fait (lecture) | absent du Secret, aucune config de tenant → défaut `true` | message « résolu » **non vérifié** ; garder ou couper (à écrire explicitement) |
| 3 Contrôle négatif « pod privilégié » | fait | pod privilégié jetable dans `kube-public` : 0 Falco, 0 Discord, 0 Wazuh, 0 Loki ; règle chargée ; chaîne OK | redémarrage réel de kube-proxy ou falco non provoqué ; bruit Discord venu de Docker Desktop (2 règles par défaut) à décider |
| 4 Historique de `k8s/secret.yaml` | fait | 5 commits, placeholders pour tous les mots de passe et secrets, une valeur par clé | branches distantes non récupérées |
| 5 Mise en cohérence | fait | 5 fichiers `schemas/` + `plan-de-commit.md` corrigés | — |
| 6 Tableaux de flux | fait | `schemas/flux-observabilite.md`, `flux-siem.md`, `flux-cicd.md`, avec contrôles réels de 20:42-20:44 | manager → indexer → dashboard, CI/CD en réel, affichage Discord |
| Mod 1 (12-05) Bruit Docker Desktop dans Falco | fait | macro `tiko_k8s_context` ajoutée à « Clear Log Activities » et « Drop and execute… » ; falco rév. 7 à 19:33:33 ; schéma OK à 19:34:46 ; 0 événement de 19:34:47 à 19:45:32 ; cas positif dans `tiko` à 19:46:19-23 (Wazuh 100107 ×2, 100102 ; Discord ×3) | absence de bruit sur 24 h non vérifiée |
| Mod 2 (12-05) Script `wazuh-deploy-rules.sh` | fait (dry-run seulement) | `--dry-run` à 19:49:00 (identique, rien à faire) et à 19:49:19 sur une copie modifiée (100199 détectée) ; validation seule à 19:50:01 (100113) ; `siem/README.md` à jour | copie réelle, redémarrage, `--rollback` réel et retour automatique non lancés (attendent l’accord de Hiba) |

## Tâches Jira (2026-12-05, à partir de 20:25)

| Tâche | État | Vérifié comment | Non vérifié / reste à décider |
|---|---|---|---|
| 3 (A4-1) `/metrics` et `up` | fait (constat) | 20:26:30 : aucun service Java n'expose `/metrics` ni `/actuator/prometheus` (code : pas de micrometer-prometheus) ; 20:26:52 : `up` = 7 cibles, 0 dans `tiko` ; métriques HTTP et JVM des 4 services présentes par OTLP | métriques Keycloak (désactivées) ; choix micrometer ou OTLP seul |
| 2 (A4-5) `kubectl exec` → Falco, Loki, Wazuh, Discord | fait | 20:28:04 `cat /etc/shadow >/dev/null` dans `postgres` (pod existant, root) : Falco Warning, Loki 1 événement, Wazuh 100103 niveau 12 (pod et fichier corrects), Discord POST OK à 20:28:06 | affichage dans le salon Discord ; 100100 (TTY) non refait |
| 1 (A4-4) Mise à 0 → Discord → « résolu » | fait | règle `DeploymentWithoutReplica` (`for: 1m`), mimir rév. 10 à 20:30:10 ; `frontend` à 0 à 20:32:39 → envoi Discord à 20:37:01 (4 min 22 s) ; remis à 1 à 20:37:02 → « résolu » envoyé à 20:41:51 ; 0 échec | affichage dans le salon ; marge faible sur 5 min (délai d’évaluation du ruler 1 min) ; inhibition et déploiements volontairement à 0 |
| 10 `flux-siem.md` | fait | § 3 script `wazuh-deploy-rules.sh` et Falco rév. 7, § 4 bruit filtré ; `--dry-run` à 20:49:19 = identique | copie réelle (tâche 11) |
| 9 RabbitMQ `eacces` | diagnostic fait | crash 12:31:09 `.erlang.cookie: eacces` ; sondes en root, `HOME=/var/lib/rabbitmq`, pas de volume, démarrage 24 s > 20 s de la 1re sonde → course probable | correctif proposé (`runAsUser: 100` + `startupProbe`), non appliqué, à valider |
| 9 RabbitMQ correctif | appliqué | Deployment `rabbitmq` seul à 20:51:36 ; 20:52:24 : uid 100, cookie 100:101, 0 `eacces`, 0 redémarrage, 4 connexions AMQP | tenue à une reprise du poste ; `apps.yaml` en écart avec 4 services Java |
| 4 (A4-5) Règle Falco `/etc/shadow` | fait | Falco rév. 8 à 11:13:03 (12-06) ; Wazuh 100116 par le script ; test 11:20:33 dans `postgres` : nouvelle règle ×1, règle par défaut ×0, Wazuh 100116 (100103 ×0), Loki ×1, Discord POST OK 11:20:34 ; Alertmanager : écart documenté | tentatives refusées non vues ; construire la sortie Alertmanager ? |
| 11 Script Wazuh en réel | fait | vraie copie, `--rollback` et redéploiement (11:14 → 11:20) ; 2 défauts corrigés (sauvegarde Windows, faux échec `pipefail`) + compte de règles exact ; 8480 règles | rollback du décodeur (jamais modifié) |
| 5 (A4-2) Tableau « Santé SmartQueue » | fait | ConfigMap chargée 11:31:33 (12-06), 9 requêtes OK ; k6 1.6.0, 12:24:31 → 12:28:33, 7197 req à 30/s, 0 401, 0 5xx, p95 45,8 ms ; tableau pendant la charge : 42 req/s, 5xx 0, p95 0,030 s | affichage navigateur ; 5xx réelles ; seuils ; requests/limits absents |
| 6 (A4-6) Tableau « Sécurité » | partiel | `securite-soc` : « Événements Falco par pod » + table « Règles × pods », rechargé 12:29:35 (12-06), requêtes OK (table : test shadow + rabbitmq) | panneaux pipeline et Kyverno : option à choisir ; faux positif « Redirect STDOUT » de la sonde rabbitmq (Wazuh 100106 niveau 12) |
| Rendu final (3 schémas Miro) | fait | `schemas/rendu-final.md` réécrit le 12-06 (contrôles 13:37-13:42) : Obs. 25/3/4, SIEM 9/2/6, CI/CD 9/8/5 (testé / non testé / non construit) ; niveaux des 23 règles Wazuh | 12 incertitudes, dont CI faisant foi (Mohamed Amine Faik) |
| T1 Métriques RabbitMQ | fait | Service annoté (15692) ; 12-06 13:54:58 `up{job="tiko/rabbitmq"}=1`, 220 séries `rabbitmq_*` |
| T2 Métriques Keycloak | fait | `KC_METRICS_ENABLED` + Service annoté (9000) ; 13:57:57 `up=1`, 62 séries `jvm_*` |
| T3 postgres-exporter | fait | v0.21.1, `make exporters`, Secret `tiko-env` ; 14:00:35 `pg_up=1`, 617 séries `pg_*` |
| T4 Exception Falco RabbitMQ | fait | Falco rév. 9 ; 10 `rabbitmq-diagnostics` → 0 événement ; `nc -e` toujours détecté (rabbitmq, postgres) |
| T5 NetworkPolicy | fait | kindnet applique ; NetworkPolicy `quarantine` (`make quarantine`) testée 14:06:08-14:06:43 |
| T6 Tests exec -it, shadow, /metrics | fait | Wazuh 100100 14:07:41, 100116 14:07:47 ; Java : `/metrics` 401/404, pas de `up`, métriques par OTLP |
