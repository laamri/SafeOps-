# Coûts et session AWS

Livrable de A2-9 (CYBER-590), story CLOUD-US2 (CYBER-624).

L'environnement est créé pour une session, puis détruit. Avec CLOUD-US4,
`bootstrap` **et le state indépendant `secrets`** restent. Le second conserve la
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
| **Total** | | **0,39** |

| Durée, création et destruction comprises | Coût |
|---|---|
| 3 heures | 1,16 |
| 8 heures | 3,10 |
| 24 heures (oubli d'une journée) | 9,30 |
| 30 jours (oubli complet) | 279 |

S'y ajoutent les coûts d'usage, faibles pour une démonstration : 0,046 par Go sortant par la NAT, 0,54 par Go de
logs EKS, 0,10 par Go et par mois d'images ECR.

Pas encore créés, à ajouter plus tard :

| Ressource | Par heure |
|---|---|
| Load balancer public et ses 2 adresses IPv4, hors trafic et hors WAF | 0,034 |
| Wazuh sur `m7i-flex.large` avec 50 Go de disque | 0,107 |

`bootstrap` coûte environ 1 USD par mois (clé KMS), plus 0,50 avec la zone DNS.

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
| `up` | crée le réseau, EKS et ECR, puis la base, et lance le job qui crée les bases des services |
| `check` | liste ce qui est facturé en ce moment, sans rien modifier ; échoue s'il reste quelque chose |
| `down` | supprime les applications Argo CD, les load balancers et les volumes, détruit la base, EKS et le réseau, puis lance `check` |

`up` et `down` demandent de taper `yes`, puis appliquent sans autre question. Compter environ 30 minutes pour `up`
et 20 à 30 minutes pour `down` (estimation, à corriger après la première session).

Les données de la base et les images ECR sont supprimées par `down` : la CI doit renvoyer les images à la session
suivante.

## En cas de problème

- **`up` s'arrête :** ce qui est créé est facturé. Corriger et relancer `up`, ou lancer `down`.
- **`down` s'arrête :** ce qui reste est facturé. Corriger et relancer `down`, qui reprend au même endroit.
- **Le cluster ne répond plus pendant `down` :** vérifier d'abord son adresse IP dans `terraform.tfvars`. En dernier
  recours, la variable `SKIP_KUBERNETES=1` saute le nettoyage Kubernetes ; supprimer alors à la main les load
  balancers et les volumes que `check` affiche.

## Tests

- `bash infra/terraform/tests/session.test.sh` : les commandes sur un vrai Kubernetes local (k3s) et un AWS simulé.
  Il faut Docker, `kubectl` et AWS CLI ; aucun compte AWS n'est utilisé.
- **A2-9, sur AWS, à faire :** après `down`, `check` ne montre plus de passerelle NAT, de load balancer, de volume EBS
  ni d'adresse IP élastique.
