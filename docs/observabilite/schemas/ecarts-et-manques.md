# Écarts et manques après la mission axe 4 (2026-12-03, mis à jour le 2026-12-04)

Ce document reprend ce qui reste ouvert après la mission. Le détail par diagramme est dans `diagramme-1-…`, `diagramme-2-…` et `diagramme-3-…-etat-reel.md`.

## 1. Fermé pendant la mission

| Manque de l'inventaire | Réponse |
|---|---|
| Logs Keycloak et gateway absents de Wazuh | alloy-node → syslog RFC5424 → décodeurs `keycloak-events` et `jwt-rejected` |
| Un seul cas d'usage SIEM | 19 règles : UC1 à UC8, règle générique, santé de la chaîne |
| Alertes 401, 5xx, latence, Keycloak, Postgres, RabbitMQ | `charts/mimir/rules/services-et-securite.yaml` |
| Tableaux de bord sécurité, services, stack | `securite-soc`, `services-red`, `sante-stack` |
| Santé de la chaîne SIEM | 4 alertes Mimir + `scripts/siem-chain-check.sh` |
| Inhibition des alertes de pod (une crashloop = 1 message Discord) | `charts/mimir/alertmanager/inhibit-rules.yaml` + `scripts/alertmanager-inhibit.sh` (2026-12-04) |
| Faux positif Falco au démarrage du manager Wazuh | exception par chemin d'exécutable dans `values/falco.yaml` (2026-12-04) |
| UC4 pod privilégié non détecté ; UC5 écriture de fichiers sensibles | règles Falco Tiko + Wazuh 100114 et 100115, testées en réel (2026-12-04) |
| Mot de passe admin Grafana faible | remplacé (Secret et base) |
| Métriques de Falcosidekick et de CoreDNS non collectées | collecte par annotation dans alloy-cluster |
| Sélecteur Loki invalide avec « All » dans `plateforme-vue-ensemble` | corrigé |

## 2. À décider (Hiba ou équipe)

1. **Inhibition** (fait le 2026-12-04) : reste à décider le seuil « 3 redémarrages en 5 min » de `PodCrashLooping` et `send_resolved` (message « résolu »). Précision du 2026-12-04, 20:30 : `send_resolved` n'est pas écrit dans `fallback.yaml`, c'est la valeur par défaut `true` qui joue. Pour le couper, il faudra l'écrire explicitement (`send_resolved: false`) dans `discord_configs`.
1. **Catalogue d'alertes** : les seuils actuels sont des propositions. Ils sont écrits dans les fichiers de règles :
   - 5 % de 5xx ;
   - p95 de 1 s ;
   - 20 réponses 401/403 en 5 min ;
   - 10 échecs Keycloak en 5 min ;
   - 5 échecs en 60 s par IP (Wazuh).
2. **Niveau DEBUG de la gateway** (`LOGGING_LEVEL_MA_ENSA_APIGATEWAY_AUTH_WEB`) : c'est la solution la moins invasive pour voir les 401, mais tout le paquet `auth.web` passe en DEBUG. La solution propre est un log INFO structuré par l'équipe (point 3).
3. **Demandes à l'équipe** (code applicatif) :
   - logger les 401 **et** les 403 en INFO, avec l'IP du client (en-tête `X-Forwarded-For`) ;
   - un journal d'accès structuré (JSON) ;
   - l'export de `audit_log`.

   Sans IP, UC3 ne peut pas être calculé par source.
4. **`stabilityLevel: public-preview` sur alloy-node** : nécessaire pour `otelcol.exporter.syslog`. À réévaluer quand le composant passera en « generally-available ».
5. **Agent Wazuh en DaemonSet** : apporte FIM (UC5 complet), le logcollector de l'hôte et l'Active Response. Il faut la clé d'enrôlement et la configuration du manager (`wazuh-docker/`).
6. **Format des logs applicatifs** (texte ou JSON) : il pèse sur les décodeurs Wazuh et sur les requêtes Loki.

## 3. Réalisable, non fait pendant la mission

| Manque | Pourquoi pas fait | Comment |
|---|---|---|
| Événements Kubernetes → Loki (diagrammes 1 et 3) | alloy-cluster a déjà eu son upgrade dans cette mission (consigne : un seul upgrade par release) | diff ci-dessous, à appliquer au prochain upgrade d'alloy-cluster |
| Ruler Loki | remplacé ici par des métriques dérivées dans Alloy, évaluées par Mimir | à décider si des alertes sur le contenu des logs sont voulues |
| postgres-exporter, métriques RabbitMQ (plugin `rabbitmq_prometheus`) et Keycloak (`KC_METRICS_ENABLED=true`) | changent `k8s-local/apps.yaml` (images ou options des services de l'équipe) | avec une annotation `prometheus.io/scrape: "true"` sur leurs Services, alloy-cluster les collectera **sans autre changement** |
| Observabilité du pipeline CI/CD | lecture seule ; choix d'option attendu | `docs/observabilite/cicd-etat-des-lieux.md` (options A, B, C) |
| Audit de l'API server | change la config kind (recréation du cluster) | `kubeadmConfigPatches` avec `audit-policy-file`, logs vers alloy-node |
| NetworkPolicy | risque de couper des flux applicatifs non inventoriés | commencer par `monitoring` et `falco` (entrées depuis Grafana et Alloy seulement) |
| Planification de `siem-chain-check.sh` | hors dépôt (poste de Hiba) | Planificateur de tâches Windows, ou avant chaque démonstration |
| Sauvegarde des PVC (Postgres, Keycloak, Mimir) | hors périmètre de cette mission | `pg_dump` planifié (déjà fait à la main le 2026-12-03) |

Diff proposé pour `observability/values/alloy-cluster.yaml` (événements Kubernetes, composant generally-available) :

```diff
+      // Kubernetes events (rollouts, OOMKilled, FailedScheduling...) of every namespace, as log lines in Loki
+      loki.source.kubernetes_events "events" {
+        job_name   = "kubernetes-events"
+        log_format = "logfmt"
+        forward_to = [loki.write.events.receiver]
+      }
+
+      loki.write "events" {
+        endpoint {
+          url = "http://loki-gateway.monitoring.svc/loki/api/v1/push"
+        }
+      }
```

Le RBAC du chart Alloy autorise déjà `events` en `get`, `list` et `watch`, comme le montre le ClusterRole en place.

## 4. Propositions pour `wazuh-docker/` (NON appliquées, à valider par Hiba)

Je n'ai lu ni modifié `wazuh-docker/` ni `ossec.conf`. Les extraits ci-dessous sont des ajouts au bloc `<ossec_config>` du manager. Les valeurs secrètes restent dans des emplacements à créer par Hiba (`****`).

**a. Alertes Wazuh de niveau 10 et plus vers Discord** (le diagramme 2 le prévoit) :

```diff
+  <integration>
+    <name>custom-discord</name>          <!-- script /var/ossec/integrations/custom-discord à ajouter -->
+    <hook_url>****</hook_url>             <!-- webhook Discord : même salon que Falcosidekick, stocké hors dépôt -->
+    <level>10</level>
+    <alert_format>json</alert_format>
+  </integration>
```

**b. Ticket Jira pour le niveau 12 et plus** : même bloc `<integration>`, avec `<name>custom-jira</name>`, `<api_key>****</api_key>` et `<level>12</level>`.

**c. Diagnostic du format RFC3164.**
- Constat : une ligne syslog RFC3164 (`<165>Dec  3 17:20:02 hôte app: …`) est reçue et décodée, mais **n'alerte pas** ; la même ligne en RFC5424 ou avec une date ISO alerte.
- Pour comprendre, activer temporairement `<logall_json>yes</logall_json>` dans `<global>`, renvoyer une ligne, lire `archives.json`, puis le désactiver.
- Ce n'est plus bloquant : Alloy envoie en RFC5424.

**d. Montage des règles depuis le dépôt**, pour ne plus copier à la main. Dans le `docker-compose.yml` du single-node :

```diff
   wazuh.manager:
     volumes:
+      - ../../SafeOps-/siem/local_rules.xml:/var/ossec/etc/rules/local_rules.xml:ro
+      - ../../SafeOps-/siem/local_decoder.xml:/var/ossec/etc/decoders/local_decoder.xml:ro
```

Le chemin relatif est à adapter. Attention : un fichier monté en lecture seule empêche aussi l'édition par le dashboard Wazuh.

**e. Réseau.** Dans `docker-compose.yml`, déclarer le réseau externe `kind` pour le manager, au lieu du `docker network connect` à la main (vérifié aujourd'hui par `wazuh-kind-network.sh`) :

```diff
+networks:
+  kind:
+    external: true
   wazuh.manager:
+    networks: [default, kind]
```

## 5. Faux positifs et limites connus

- **Exception Falco des démons Wazuh** : par chemin (`/var/ossec/bin/wazuh-syscheckd`, `wazuh-modulesd`), car `container.name` est vide pour les conteneurs Docker hors cluster. Un binaire déposé à ce chemin dans un pod échapperait à `Read sensitive file untrusted`, et à elle seule.
- **Lien « Source » des alertes** : pointe vers `/graph`, absent de Grafana. Il faut une URL publique et un gabarit Discord.

- **Règle 100106** (Redirect STDOUT/STDIN to Network Connection) : déclenchée par le `nc` que `wazuh-kind-network.sh` lance dans le pod Falcosidekick. Elle est attendue. Exception possible : une règle Wazuh de niveau 0 avec `if_sid 100106` sur `output_fields.k8s.pod.name` qui commence par `falco-falcosidekick`, par motif et non par nom exact.
- **UC1 derrière un port-forward** : `srcip` est le même pour tous les utilisateurs, donc le seuil de 5 en 60 s est global.
- **Compteurs Alloy** (`loki_process_custom_keycloak_events_total`) : ils repartent à zéro quand alloy-node recharge sa config. Les règles utilisent `increase()`, qui gère ces remises à zéro.
- **UDP** : ni Falcosidekick ni Alloy ne voient un manager Wazuh arrêté. Seul `siem-chain-check.sh` le détecte.

## 6. Constats de la passe de clôture (2026-12-04, 20:27-20:45)

| Constat | Preuve | Reste à décider |
|---|---|---|
| **Bruit Falco venu de Docker Desktop.** Falco lit le noyau de toute la VM, donc aussi l'activité hors kind. Deux règles par défaut ont envoyé 3 messages Discord : « Clear Log Activities » (20:17:22, 20:17:27 ; `dpkg.log` dans un snapshot containerd, sans namespace Kubernetes) et « Drop and execute new binary in container » (20:36:19, Critical, `esbuild`, sans conteneur) | logs de Falco et de Falcosidekick | exception par motif (événements sans `k8s.ns.name`), ou garder la visibilité sur l'hôte |
| **RabbitMQ redémarre en boucle** depuis le redémarrage de Docker : `Error when reading /var/lib/rabbitmq/.erlang.cookie: eacces` (droits du fichier sur le volume). 9 redémarrages à 20:33 | `kubectl logs --previous` ; alerte `PodRestartingOften` active | correctif (droits du volume, ou `fsGroup`) : à proposer à l'équipe, rien n'est modifié |
| **Grafana lente** : `/api/health` en 8,9 s, sonde de disponibilité à 1 s, donc pod à 1/2 (non prêt). Il répond quand même par `port-forward` | `kubectl describe`, `curl` | cause non établie (CPU ou base SQLite, non mesuré : `kubectl top` indisponible) |
| **Disque `C:` et `docker_data.vhdx` non surveillés.** `NodeDiskAlmostFull` ne voit que les systèmes de fichiers de la VM. Le `.vhdx` (136 Go) ne rétrécit pas tout seul | mesures du journal | surveillance côté Windows, ou compactage manuel planifié |
| **Historique git de `k8s/secret.yaml` : fermé.** 5 commits, toutes branches connues localement. Mots de passe et secrets = placeholders ; chaque clé n'a jamais eu qu'une seule valeur | analyse en mémoire, empreintes, aucune valeur affichée | rien |
