# SIEM Wazuh : décodeurs et règles locales de Tiko (axe 4)

Fichiers :
- `local_decoder.xml` : décodeurs, copiés dans `/var/ossec/etc/decoders/local_decoder.xml` du manager ;
- `local_rules.xml` : règles, copiées dans `/var/ossec/etc/rules/local_rules.xml`.

Principe : les règles reconnaissent un **motif** (nom de règle Falco, type d'événement Keycloak, motif de log), jamais un nom de service.

## 1. Comment les logs arrivent au manager (syslog 514/UDP)

| Source | Transport | Format | Décodeur |
|---|---|---|---|
| Falco (appels système) | Falcosidekick, sortie `syslog` | `<date ISO> <pod> Falco[1]: {JSON}` | `falco` (JSON_Decoder après `Falco[n]: `) |
| Événements Keycloak (`[org.keycloak.events]`) | `alloy-node`, branche `loki.process "security"` puis `otelcol.exporter.syslog` | RFC5424, appname `tiko-logs`, hostname = pod | `keycloak-events` + champs frères |
| Rejets 401 de la gateway (`JwtAuthenticationFilter : rejected`, niveau DEBUG) | `alloy-node`, même branche | RFC5424 | `jwt-rejected` + champs frères |

Points d'attention :
- **RFC5424 obligatoire pour Alloy.** Les lignes RFC3164 (`<165>Dec  3 17:20:02 …`) sont décodées par le manager mais **n'alertent pas**. C'est vérifié avec `nc` le 2026-12-03 ; `wazuh-logtest`, lui, les note correctement.
- **Réseau.** Le manager doit être sur le réseau Docker `kind` : vérifier avec `observability/scripts/wazuh-kind-network.sh`.
- **Pas de date dans les décodeurs.** Les décodeurs s'accrochent au texte (`prematch`), pas à l'en-tête syslog. Ils marchent donc avec les deux formats d'en-tête.

## 2. Règles

Niveaux : 3 = trace visible, 5 = à surveiller, 8 = anomalie, 10 = alerte, 12 = grave, 14 = critique.

| Id | Cas d'usage | Objectif | Source (motif) | MITRE | Niveau | Comment tester |
|---|---|---|---|---|---|---|
| 100101 | base Falco | Rendre visible tout événement Falco décodé | décodeur `falco`, champ `rule` non vide | (selon la règle) | 3 | n'importe quel événement Falco |
| 100113 | santé de la chaîne | Prouver que Falcosidekick atteint Wazuh | `rule` = `SIEM chain health check` (événement Debug posté sur `/` par le script, filtré de Discord) ou `Test rule` (POST `/test`, que Falcosidekick envoie **toujours** à Discord, quel que soit `minimumpriority`) | aucun | 3 | `observability/scripts/siem-chain-check.sh` (n'utilise pas `/test`) |
| 100100 | UC2 | Shell interactif dans un conteneur | `Terminal shell in container` | T1059 | 12 | shell avec TTY dans un pod jetable (voir § 3) |
| 100102 | UC2 | Exécution non prévue (shell non sûr, binaire déposé, exécution en mémoire) | `Run shell untrusted`, `System user interactive`, `Drop and execute new binary in container`, `Execution from /dev/shm`, `Fileless execution via memfd_create` | T1059, T1105 | 12 | `wazuh-logtest` |
| 100103 | UC6 | Lecture d'un fichier sensible (hors `/etc/shadow` et `/etc/gshadow` dans un conteneur applicatif, laissés à 100116 depuis le 2026-12-06) | `Read sensitive file untrusted`, `Read sensitive file trusted after startup`, `Directory traversal monitored file read` | T1003.008 | 12 | réel le 2026-12-05 (`cat /etc/shadow` dans `postgres`) ; depuis le 12-06, ce cas donne 100116 |
| 100116 | UC6 | Empreintes de mots de passe lues dans un conteneur applicatif, par n'importe quel processus | règle Falco Tiko `Read shadow file in workload container` (`/etc/shadow`, `/etc/gshadow`, hors namespaces plateforme) | T1003.008 | 12 | réel : `cat /etc/shadow > /dev/null` dans le pod `postgres` existant (2026-12-06, 11:20) |
| 100104 | UC6 | Recherche de clés, mots de passe ou identifiants cloud | `Search Private Keys or Passwords`, `Find AWS Credentials` | T1552.001 | 10 | `wazuh-logtest` |
| 100105 | UC8 | Contact de l'API Kubernetes depuis un conteneur | `Contact K8S API Server From Container` | T1613 | 10 | `wazuh-logtest` |
| 100106 | UC8 | Outil réseau, reverse shell, socket brute | `Netcat Remote Code Execution in Container`, `Redirect STDOUT/STDIN to Network Connection in Container`, `Packet socket created in container`, `Disallowed SSH Connection Non Standard Port` | T1059.004, T1095 | 12 | observée en réel le 2026-12-03 (17:11, Redirect STDOUT) |
| 100107 | UC8 | Effacement de logs | `Clear Log Activities` | T1070.002 | 12 | `wazuh-logtest` ; ligne envoyée par `nc` |
| 100108 | UC5 (sans FIM) | Lien créé sur un fichier sensible | `Create Symlink Over Sensitive Files`, `Create Hardlink Over Sensitive Files` | T1222.002 | 10 | réel : `ln -s /etc/shadow /tmp/s` et `ln /etc/shadow /tmp/h` dans un pod jetable (2026-12-03) |
| 100109 | UC5 (sans FIM) | Suppression massive de données | `Remove Bulk Data from Disk` | T1485 | 12 | réel : `shred -u` sur un fichier de `/tmp` dans un pod jetable (2026-12-03) |
| 100110 | UC4 | Évasion d'un conteneur privilégié vers l'hôte | `Debugfs Launched in Privileged Container`, `Detect release_agent File Container Escapes`, `Linux Kernel Module Injection Detected` | T1611 | 14 | réel (Debugfs) : pod jetable `privileged: true`, busybox copié en `/tmp/debugfs` puis lancé (2026-12-03) ; les deux autres noms : `wazuh-logtest` |
| 100111 | UC4 | Injection de processus | `PTRACE attached to process`, `PTRACE anti-debug attempt` | T1055.008 | 10 | réel : `ptrace(PTRACE_ATTACH)` en python (ctypes) dans un pod jetable (2026-12-04) |
| 100114 | UC4 | Pod privilégié démarré hors des namespaces plateforme | règle Falco Tiko `Privileged container started in workload namespace` (`observability/values/falco.yaml`) | T1610, T1611 | 12 | réel : pod jetable `privileged: true` (2026-12-04) |
| 100115 | UC5 (sans FIM) | Fichier sensible ouvert en écriture dans un conteneur applicatif | règle Falco Tiko `Write to sensitive file in workload container` | T1098, T1565.001 | 12 | réel : ajout d'une ligne à `/etc/passwd` dans un pod jetable (2026-12-04) |
| 100112 | Falco générique | Toute règle Falco future de priorité Error ou plus, non couverte au-dessus | champ `priority` = Emergency, Alert, Critical ou Error | aucun | 10 | `wazuh-logtest` (règle inconnue, priorité Critical) |
| 100120 | base Keycloak | Reconnaître une ligne d'événement Keycloak (pas d'alerte) | décodeur `keycloak-events` | aucun | 0 | aucun |
| 100121 | UC1 | Échec de connexion | `kc_event` = `LOGIN_ERROR` | T1110 | 5 | mauvais mot de passe sur la page de connexion |
| 100122 | UC1 | Force brute : 5 échecs en 60 s depuis la même IP | fréquence sur 100121, `same_srcip` | T1110.001 | 10 | 5 mauvais mots de passe en moins d'une minute |
| 100123 | UC7 | Action d'administration Keycloak (rôles, clients, utilisateurs, réglages du realm) | champ `kc_admin_op` présent (`CREATE`, `UPDATE`, `DELETE`, `ACTION`) | T1098 | 8 | modifier un réglage dans la console d'admin ou avec `kcadm` |
| 100130 | UC3 | Requête rejetée par le filtre JWT (401) | `JwtAuthenticationFilter : rejected` | aucun | 3 | `curl -H "Authorization: Bearer faux" <gateway>/api/queues` |
| 100131 | UC3 | Rafale de rejets : 20 en 5 min | fréquence sur 100130 | T1110, T1190 | 8 | 21 requêtes avec un faux jeton |

Limites connues :
- **UC1.** `srcip` est l'adresse vue par Keycloak. Derrière un port-forward ou un proxy, c'est la même pour tout le monde, donc la règle se déclenche sur 5 échecs de tous les utilisateurs confondus.
- **UC3.**
  - Le log de la gateway ne contient pas l'IP du client, donc la rafale n'est pas calculée par IP.
  - Les 403 ne sont pas journalisés : c'est du code applicatif, à demander à l'équipe.
  - L'alerte Mimir `GatewayUnauthorizedBurst` complète la règle par service.
- **UC5.** Pas de FIM (syscheck), faute d'agent Wazuh. Falco voit les liens, les suppressions massives et, depuis le 2026-12-04, l'ouverture en écriture de fichiers sensibles (règle Tiko, 100115). Il ne voit ni le contenu réel ni les empreintes.
- **Faux positif Wazuh (corrigé le 2026-12-04).** Au démarrage du manager, `wazuh-syscheckd` et `wazuh-modulesd` lisent `/etc/shadow`. Ces lectures sont exclues de `Read sensitive file untrusted` par chemin d'exécutable (`observability/values/falco.yaml`).
- **UC4.** Le volet « pod instable » est traité par Mimir (`PodRestartingOften`, `PodNotReady`), pas par Wazuh.

## 3. Déployer et tester

Le manager ne relit les règles qu'au redémarrage. `wazuh-logtest`, lui, les relit depuis le disque à chaque session : on peut donc valider avant de redémarrer. Le script `observability/scripts/wazuh-deploy-rules.sh` fait tout cela (depuis la racine du dépôt, en Git Bash) :

```bash
observability/scripts/wazuh-deploy-rules.sh --dry-run    # montre ce qui changerait (ids de règles ajoutés/retirés), ne change rien
observability/scripts/wazuh-deploy-rules.sh              # déploie
observability/scripts/wazuh-deploy-rules.sh --rollback   # remet la dernière sauvegarde, valide, redémarre
```

Ce qu'il fait :

1. Il compare le sha256 de `siem/local_rules.xml` et `siem/local_decoder.xml` avec les fichiers du manager. S'ils sont identiques, il s'arrête sans rien changer.
2. Il sauvegarde les fichiers du manager hors du dépôt, dans `~/tiko-backups/wazuh-rules/<date>/` (variable `BACKUP_DIR`).
3. Il copie les nouveaux fichiers, avec le propriétaire `wazuh:wazuh` et le mode 660.
4. Il valide de deux façons : `wazuh-analysisd -t`, puis une ligne de test Falco qui doit donner la règle 100113 dans `wazuh-logtest`.
5. Il redémarre le manager seulement si la validation passe. Sinon, il remet la sauvegarde en place et ne redémarre pas.

Pour tester d'autres lignes à la main : `docker exec -i single-node-wazuh.manager-1 /var/ossec/bin/wazuh-logtest < lignes-de-test.txt` (une ligne par événement ; le résultat sort sur stderr).

**Tester UC2 en réel.** Il faut un vrai TTY, que `kubectl exec -t` n'obtient pas depuis un outil non interactif. Depuis le nœud kind :

```bash
CID=$(docker exec tiko-control-plane crictl ps --name <pod jetable> -q | head -1)
docker exec tiko-control-plane script -qec "crictl exec -it $CID sh -c exit" /dev/null
```

**Lire les alertes.**

```bash
docker exec single-node-wazuh.manager-1 grep '"id":"1001' /var/ossec/logs/alerts/alerts.json | tail
```

Le tableau de bord Wazuh permet aussi le filtre `rule.id:1001*`.
