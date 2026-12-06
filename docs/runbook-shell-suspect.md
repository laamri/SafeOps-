# Runbook : shell suspect dans un conteneur (CYBER-606)

Rédigé le 2026-12-06. Les commandes et les requêtes ci-dessous ont été vérifiées en lecture sur la stack réelle (cluster kind `tiko`) ce jour-là. Ce qui n'a pas été vérifié est marqué « à confirmer ».

**Statut de l'exercice.** L'exercice avec l'Axe 5 n'a **pas encore eu lieu** : il reste à jouer. Ce runbook n'a été déroulé que par morceaux, en test technique (voir `docs/observabilite/journal-claude-code.md`, 12-06, tâches T5 et T6).

**Périmètre.** Un shell interactif ouvert dans un conteneur applicatif (namespace `tiko`), éventuellement suivi d'une lecture de `/etc/shadow`. Aucune valeur de secret ne doit apparaître dans les notes de l'incident.

---

## 1. Détection

| Signal | Où | Niveau | Exemple réel (12-06) |
|---|---|---|---|
| Falco, règle par défaut « Terminal shell in container » (« A shell was spawned in a container with an attached terminal ») | Loki, tableau Grafana `securite-soc` | Falco `Notice` : **pas d'envoi Discord** (`values/falco.yaml` : Discord filtré à `warning` et plus) | 14:07:41, pod `frontend-7448b48b4c-d4hkg` |
| Wazuh **100100** « Falco: shell opened in a container (namespace …) » | Wazuh (dashboard, `alerts.json` du manager) | 12, MITRE T1059 | 14:07:41.416 |
| Falco, règle Tiko « Read shadow file in workload container » | Loki, `securite-soc`, Discord (priorité `Warning`) | Falco `Warning` | 14:07:47, pod jetable `t6-shadow-test` |
| Wazuh **100116** « Falco: password hash file read in a container » | Wazuh | 12, MITRE T1003.008 | 14:07:47.540 |

**Où regarder.**
- **Grafana**, tableau « Sécurité - vue SOC » (uid `securite-soc`) : panneaux « Événements Falco par règle », « Événements Falco par pod », « Règles × pods (période affichée) », « Événements Falco Warning et plus ». Accès local : `kubectl port-forward -n monitoring svc/grafana 13000:80`, puis `http://127.0.0.1:13000`.
- **Loki** (Explore, source `loki`) : requêtes de la partie 2.
- **Wazuh** : dashboard `https://127.0.0.1:8443`, filtre `rule.id:100100` ou `rule.id:100116` (à confirmer : l'écran n'a pas été ouvert, seule la page de connexion répond 200). En ligne de commande, sur l'hôte Docker :

```powershell
docker exec single-node-wazuh.manager-1 sh -c "grep -E '\"id\":\"1001(00|16)\"' /var/ossec/logs/alerts/alerts.json | tail -5"
```

---

## 2. Triage

But : savoir **quel pod, quel namespace, quel processus, sous quel utilisateur**, et si d'autres règles ont suivi.

**Le pod et son nœud.**

```powershell
kubectl get pod -n tiko <pod> -o wide
kubectl describe pod -n tiko <pod>
```

**Requêtes LogQL vérifiées le 12-06 (Loki, labels réels de la stack).** Les événements Falco portent `source="syscall"`, `rule`, `priority`, `k8s_ns_name`, `k8s_pod_name`. Les logs des pods portent `namespace`, `pod`, `container`.

1. Tous les shells interactifs :
   ```logql
   {source="syscall", rule="Terminal shell in container"}
   ```
2. Les shells, avec l'essentiel sur une ligne (namespace/pod, uid dans le conteneur, processus, parent, commande) :
   ```logql
   {source="syscall", rule="Terminal shell in container"} | regexp `user_uid=(?P<uid>\S+) .* process=(?P<proc>\S+) .* parent=(?P<parent>\S+) command=(?P<cmd>.+) terminal=` | line_format "{{.k8s_ns_name}}/{{.k8s_pod_name}} uid={{.uid}} proc={{.proc}} parent={{.parent}} cmd={{.cmd}}"
   ```
   Résultat réel : `tiko/frontend-7448b48b4c-d4hkg uid=101 proc=sh parent=<NA> cmd=sh -c exit`.
3. Les lectures de `/etc/shadow`, résumées :
   ```logql
   {source="syscall", rule="Read shadow file in workload container"} | regexp `file=(?P<file>\S+) ns=\S+ pod=\S+ container=\S+ cmd=(?P<cmd>.+) exe=\S+ user=(?P<user>[^)]+)\)` | line_format "{{.k8s_ns_name}}/{{.k8s_pod_name}} user={{.user}} file={{.file}} cmd={{.cmd}}"
   ```
4. Tout ce que Falco a vu sur le pod suspect (chronologie) :
   ```logql
   {source="syscall", k8s_ns_name="tiko", k8s_pod_name="<pod>"}
   ```
5. Bilan par règle et par pod sur 24 h (requête instantanée) :
   ```logql
   sum by (rule, priority, k8s_pod_name) (count_over_time({source="syscall", k8s_ns_name="tiko"}[24h]))
   ```
6. Les logs applicatifs du pod :
   ```logql
   {namespace="tiko", pod="<pod>"}
   ```

**Qui a lancé la commande.**
- Falco donne l'utilisateur **dans le conteneur** (`user_uid`, `user`) et `user_loginuid=-1` pour un `kubectl exec`.
- L'**identité Kubernetes** de la personne qui a fait `kubectl exec` n'est **pas disponible** : l'audit de l'API server n'est pas construit (absent des values). À confirmer avec l'équipe : qui a des droits `pods/exec` sur `tiko`.

**Questions de triage.**
- Le pod est-il un pod applicatif connu (Deployment de `k8s-local/apps.yaml`) ou un pod inconnu ?
- D'autres règles ont-elles suivi sur le même pod : redirection réseau (Wazuh 100106), binaire déposé (100102), effacement de logs (100107) ?
- S'agit-il d'un test annoncé ? Le noter, sans le présumer.

---

## 3. Confinement

**Mettre le pod en quarantaine, sans le supprimer** : les preuves (processus, fichiers, logs) restent disponibles.

```powershell
kubectl label pod <pod> -n tiko quarantine=true
```

- La NetworkPolicy `quarantine` (fichier versionné `observability/security/quarantine-networkpolicy.yaml`, appliquée par `make quarantine` depuis `observability/`) sélectionne tout pod `quarantine=true` du namespace `tiko`. Elle coupe l'**entrée**, la **sortie** et le **DNS**.
- Le label n'est pas dans le sélecteur du ReplicaSet : le pod reste rattaché à son Deployment, qui n'en crée pas un autre.
- Testé le 12-06 sur un pod jetable : label posé à 14:06:08 → entrée, sortie vers une IP de pod et sortie par nom DNS coupées ; pod toujours `Running`.
- **À confirmer** : une connexion **déjà ouverte** au moment de la pose du label n'a pas été testée. Elle n'est peut-être pas coupée.

Vérifier que la politique existe et que le label est posé :

```powershell
kubectl get networkpolicy quarantine -n tiko
kubectl get pod <pod> -n tiko --show-labels
```

**Conserver les preuves avant toute autre action** : exporter les requêtes LogQL de la partie 2, noter les heures, les alertes Wazuh (identifiants et heures, sans valeur sensible), et la description du pod (`kubectl get pod <pod> -n tiko -o yaml`).

**Lever la quarantaine** (seulement si l'alerte est écartée, par exemple un test annoncé) :

```powershell
kubectl label pod <pod> -n tiko quarantine-
```

Testé le 12-06 : label retiré à 14:06:43 → entrée et sortie rétablies.

---

## 4. Éradication

**Règle : on redéploie une image saine construite depuis Git. Jamais de correctif manuel dans le cluster** (pas de `kubectl exec` pour « réparer », pas de `kubectl edit`).

1. Identifier le commit sain dans Git (branche de référence : à confirmer avec l'Axe 1).
2. Construire les images depuis ce commit et les charger dans kind (déploiement local actuel) :
   ```powershell
   & "C:\Program Files\Git\bin\bash.exe" -c "CLUSTER=tiko bash k8s-local/load.sh"
   ```
   `load.sh` construit `smartqueue/<service>:dev` depuis `backend/` et `frontend/`, puis les charge dans le cluster `tiko`.
3. Remplacer le pod compromis par un pod neuf issu de cette image :
   ```powershell
   kubectl rollout restart deployment/<deployment> -n tiko
   kubectl rollout status deployment/<deployment> -n tiko
   ```
   Le pod en quarantaine appartient à l'ancien ReplicaSet. Il est supprimé à la fin du déploiement : **exporter les preuves avant**.
4. Si la cause est dans la configuration (manifeste, values), corriger le fichier dans le dépôt, puis appliquer ce fichier.

**Limites connues.**
- Le tag `:dev` est réutilisé : on ne peut pas prouver par le tag seul quelle version tourne. L'identifiant d'image (`kubectl get pod <pod> -n tiko -o jsonpath='{.status.containerStatuses[0].imageID}'`) donne l'empreinte.
- Le déploiement par la CD (`cd.yml`, job `deploy`) n'a jamais été exécuté (`rendu-final.md`, section 3). Le chemin d'éradication en production reste à confirmer avec l'Axe 1.

---

## 5. Retour à la normale

| Vérification | Commande ou requête | Attendu |
|---|---|---|
| Pods de `tiko` | `kubectl get pods -n tiko` | tous `Running` et prêts, aucun pod `quarantine=true` restant (`kubectl get pods -n tiko -l quarantine=true` → aucun) |
| Alertes Mimir | Grafana, Alerting, ou l'API du ruler Mimir (`/prometheus/api/v1/alerts`) | aucune alerte `firing` liée à l'incident ; « résolu » reçu sur Discord si une alerte avait été envoyée |
| Falco silencieux sur le pod | `sum by (rule, k8s_pod_name) (count_over_time({source="syscall", k8s_ns_name="tiko"}[30m]))` | plus d'événement « Terminal shell in container » ni « Read shadow file… » sur le nouveau pod |
| Wazuh silencieux | commande `alerts.json` de la partie 1 | plus de 100100 ni 100116 après l'heure du redéploiement |
| Santé de la chaîne SIEM | `bash observability/scripts/siem-chain-check.sh` | « RÉSULTAT : chaîne SIEM OK » (envoie un événement de test de priorité Debug, non transmis à Discord, et attend la règle Wazuh 100113) |

Clore l'incident par un postmortem sans recherche de coupable : `docs/postmortem-modele.md`.
