# Coûts et session AWS

Livrable de A2-9 (CYBER-590), story CLOUD-US2 (CYBER-624).

L'environnement est créé pour une session, puis détruit. Avec CLOUD-US4,
`bootstrap`, `security` **et le state indépendant `secrets`** restent. Le dernier conserve la
clé KMS applicative et six conteneurs Secrets Manager, qui restent facturés.
Voir le [mode opératoire et la migration](../infra/terraform/secrets/README.md).
Les chiffres ci-dessous sont les estimations historiques du 12 décembre, avant
ce changement de rétention ; ils ne représentent pas le coût actuel complet.

## Coût d'une session

Prix publics AWS à la demande pour eu-north-1, relevés le 2026-12-12 dans les
[listes de prix AWS](https://docs.aws.amazon.com/awsaccountbilling/latest/aboutv2/using-price-list-query-api.html),
en USD et hors taxes. Les crédits du Free Plan paient ces montants.

| Ressource | Prix unitaire | Par heure |
|---|---|---|
| 2 nœuds `m7i-flex.large` | 0,10175 par heure | 0,204 |
| Cluster EKS | 0,10 par heure | 0,100 |
| Passerelle NAT | 0,046 par heure | 0,046 |
| RDS `db.t4g.micro` | 0,016 par heure | 0,016 |
| Disques des nœuds, 60 Go gp3 | 0,0836 par Go et par mois | 0,007 |
| Adresse IPv4 publique de la NAT | 0,005 par heure | 0,005 |
| 3 clés KMS | 1 par mois | 0,004 |
| Disque RDS, 20 Go gp3 | 0,12 par Go et par mois | 0,003 |
| 5 secrets | 0,40 par mois | 0,003 |
| Load balancer public | 0,02394 par heure | 0,024 |
| WAF et ses 6 règles | 5, plus 1 par règle, par mois | 0,015 |
| 2 adresses IPv4 publiques du load balancer | 0,005 par heure | 0,010 |
| **Total** | | **0,44** |

| Durée, création et destruction comprises | Coût |
|---|---|
| 3 heures | 1,31 |
| 8 heures | 3,49 |
| 24 heures (oubli d'une journée) | 10,48 |
| 30 jours (oubli complet) | 314 |

S'y ajoutent les coûts d'usage, faibles pour une démonstration : 0,046 par Go sortant par la NAT, 0,54 par Go de
logs EKS, 0,60 par million de requêtes du WAF, 0,0076 par unité de capacité et
par heure du load balancer. Sans certificat, `up` ne crée ni le load balancer ni le WAF : 0,39 par heure.

Pas encore créés, à ajouter plus tard :

| Ressource | Par heure |
|---|---|
| Wazuh sur `m7i-flex.large` avec 50 Go de disque | 0,107 |

`bootstrap` coûte environ 2 USD par mois (clés KMS de l'état et des images), plus 0,50 avec la zone DNS et 0,10
par Go d'images ECR stockées (20 images au plus par service). Le certificat est gratuit.
`security` (audit) coûte environ 1 USD par mois (clé KMS).

## Avant la première session

1. `bootstrap` est appliqué et `infra/terraform/backend.hcl` existe.
   Le state `secrets` est aussi provisionné/migré séparément ; `session.sh up`
   le lit mais ne le crée pas, et `down` ne le détruit jamais.
2. `infra/terraform/platform/terraform.tfvars` contient l'adresse IP publique de la personne qui lance la session
   (voir [acces-eks.md](acces-eks.md)).
3. Terraform, AWS CLI et `kubectl` sont installés, et la session AWS est ouverte : `aws login --profile tiko`.

## Commandes

Depuis la racine du dépôt, dans PowerShell. Le chemin complet est nécessaire : `bash` seul y lance WSL.

```powershell
& "C:\Program Files\Git\bin\bash.exe" infra/terraform/session.sh up
```

```powershell
& "C:\Program Files\Git\bin\bash.exe" infra/terraform/session.sh check
```

```powershell
& "C:\Program Files\Git\bin\bash.exe" infra/terraform/session.sh down
```

Avec `make` (Linux, macOS) : `make -C infra/terraform up`, `check` ou `down`.

| Commande | Ce qu'elle fait |
|---|---|
| `up` | crée le réseau et EKS, puis la base, lance le job qui crée les bases des services, ajoute l'entrée publique HTTPS si le certificat est prêt, puis installe Argo CD |
| `check` | liste ce qui est facturé en ce moment, sans rien modifier ; échoue s'il reste quelque chose |
| `down` | supprime les applications Argo CD, les load balancers et les volumes, détruit la base, EKS et le réseau, puis lance `check` |

`up` et `down` demandent de taper `yes`, puis appliquent sans autre question. Compter environ 30 minutes pour `up`
et 20 à 30 minutes pour `down`.

Les données de la base sont supprimées par `down`. Les images ECR restent : elles sont dans `bootstrap`, et les versions
écrites dans Git par les PR GitOps de la CI pointent toujours vers une image existante.

## En cas de problème

- **`up` s'arrête :** ce qui est créé est facturé. Corriger et relancer `up`, ou lancer `down`.
- **`down` s'arrête :** ce qui reste est facturé. Corriger et relancer `down`, qui reprend au même endroit.
- **L'adresse IP a changé depuis `up` :** le script le détecte et donne la nouvelle. La mettre dans
  `platform/terraform.tfvars`, lancer `terraform -chdir=infra/terraform/platform apply`, puis relancer la commande. Si
  AWS répond `update in progress`, attendre quelques minutes et recommencer.
- **Le cluster ne répond toujours pas pendant `down` :** en dernier recours, la variable `SKIP_KUBERNETES=1`
  saute le nettoyage Kubernetes ; supprimer alors à la main les load balancers et les volumes que `check` affiche.

## Tests

- `bash infra/terraform/tests/session.test.sh` : les commandes sur un vrai Kubernetes local (k3s) et un AWS simulé.
  Il faut Docker, `kubectl` et AWS CLI ; aucun compte AWS n'est utilisé.
- **Sur AWS, le 2026-12-12 :** premier cycle complet réussi.

| Tâche | Vérifié |
|---|---|
| A2-2 | deux `plan` en même temps : le second est refusé (`Error acquiring the state lock`) |
| A2-3 | seul `tiko-alb` est ouvert à Internet, sur 80 et 443 |
| A2-5 | même tag envoyé deux fois : refusé, la première image reste |
| A2-7 | 2 nœuds `Ready`, volume de 1 Go créé, écrit et supprimé. Il n'était pas chiffré : réglage ajouté ensuite, à vérifier à la prochaine session |
| CYBER-625 | chaque service n'ouvre que sa base, ne peut pas en créer, et doit utiliser TLS |
| A2-9 | après `down`, plus rien de facturé à l'heure ; Kubernetes n'avait créé aucun load balancer à supprimer |
