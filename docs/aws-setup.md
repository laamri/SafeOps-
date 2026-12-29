# Configuration AWS de Tiko

Livrable de A2-1 (CYBER-582), story CLOUD-US2 (CYBER-624).

## Compte

- Compte créé avec la **nouvelle expérience AWS** (comptes par projet, AWS Builder ID), **Free Plan**.
- Le projet **Tiko** a son propre identifiant de compte AWS. Il partage les **100 USD de crédits** avec
  un autre projet du même compte Builder ID.
- Le Free Plan s'arrête après 6 mois ou quand les crédits sont épuisés : le compte est alors suspendu,
  puis effacé au bout de 90 jours sans passage au Paid Plan.
- Ce qui n'est pas disponible sur ce compte : GuardDuty, IAM Identity Center, Organizations, le choix
  de la région. Les fonctions avancées ne doivent pas être activées : c'est irréversible et cela
  supprime la limite de dépense.

## Région

**eu-north-1 (Stockholm).** Elle est imposée par AWS d'après le pays de l'adresse de contact et ne
peut pas être changée. Vérification : AWS Settings > Project > Overview > Additional Info > Region.
Toutes les racines Terraform l'utilisent par défaut (variable `region`).

## Accès

- Pas d'utilisateur root : le compte appartient à l'AWS Builder ID de la personne qui l'a créé ; la MFA se règle sur ce Builder ID.
- Chaque membre qui touche AWS est **invité au projet Tiko** depuis AWS Settings > Team, avec son propre
  AWS Builder ID. Personne ne partage d'identifiants.
- Les membres invités ont un accès administrateur au projet, sans accès à la facturation ni à la
  limite de dépense. On ne peut pas restreindre leurs droits par service.
- Accès en ligne de commande : `aws login` (AWS CLI 2.32 ou plus), sans clé d'accès. Les utilisateurs
  IAM ne servent qu'à l'accès programmatique.

## Accès de la CI (A2-4)

Jira prévoit un rôle OIDC sans clé stockée. Le compte n'a pas la page « Identity providers » : GitHub Actions utilise
donc l'utilisateur IAM `github-actions-terraform` avec une clé d'accès. C'est un écart de sécurité à citer dans le
rapport : une clé longue durée reste valable tant qu'on ne la supprime pas.

- **Droits nécessaires :** envoyer des images dans les dépôts ECR `tiko/*`, rien d'autre. C'est la politique
  `tiko-ecr-push`, créée par `infra/terraform/bootstrap/ci.tf`. Le workflow `images-ecr` l'utilise pour copier les
  images de ghcr.io vers ECR (`docs/ci-cd.md`).
- **Clé :** créée à la main et collée directement dans les secrets du dépôt GitHub (`AWS_ACCESS_KEY_ID`,
  `AWS_SECRET_ACCESS_KEY`). Jamais dans un fichier, un message ou l'état Terraform.
- **Région :** `eu-north-1` dans le workflow. Le compte refuse les autres régions, même avec les bons droits.
- **Rotation :** au moins à la fin de chaque sprint, et tout de suite en cas de doute. Créer la nouvelle clé, mettre à
  jour les deux secrets GitHub, vérifier un workflow, puis désactiver et supprimer l'ancienne.

## Budget

- Budget mensuel `tiko-monthly`, créé par Terraform dans `infra/terraform/bootstrap` avant toute autre
  ressource.
- Montant par défaut : 50 USD (variable `monthly_budget_usd`).
- Alertes e-mail à 50 %, 80 % et 100 % du montant, envoyées à toute l'équipe (variable
  `budget_alert_emails`, dans `terraform.tfvars`, hors Git).
- Les dépenses payées par les crédits sont comptées : sinon aucune alerte ne partirait pendant que les
  crédits s'épuisent.
- Les alertes préviennent avec un délai et n'arrêtent rien. Le vrai garde-fou reste la destruction de
  l'environnement après chaque session (A2-9).

**Test (A2-1).** Mettre `monthly_budget_usd = 1` dans `terraform.tfvars`, appliquer, attendre l'e-mail
d'alerte, puis remettre le montant réel et appliquer de nouveau. AWS évalue les budgets quelques fois
par jour : l'e-mail peut mettre plusieurs heures à arriver.

## E-mails (CYBER-634)

Sur AWS, Amazon SES remplace Mailpit. En local, Mailpit reste utilisé. Organization Service et Keycloak envoient
tous les deux depuis `no-reply@maw3id.lat` (`TIKO_MAIL_FROM`), par SMTP sur le port 587 avec STARTTLS.

Ce que fait Terraform (`infra/terraform/bootstrap/ses.tf`) :

- le domaine dans SES, signé en DKIM avec une clé de 2048 bits, et ses 3 enregistrements DKIM dans la zone DNS ;
- l'enregistrement DMARC `_dmarc.<domaine>` en `p=none` : rien n'est refusé tant qu'on vérifie que tous les e-mails
  passent. Ensuite, passer à `p=quarantine` pour que personne ne puisse envoyer en se faisant passer pour le domaine.

L'utilisateur SMTP n'est pas dans Terraform : son mot de passe se retrouverait dans l'état.

### Mise en place, une seule fois

1. Appliquer `bootstrap` : le plan doit annoncer 5 ressources à ajouter (le domaine, 3 DKIM, DMARC) et rien d'autre.
2. Attendre la vérification du domaine, quelques minutes en général, 72 heures au plus :
   `aws sesv2 get-email-identity --email-identity maw3id.lat --query VerificationStatus` doit répondre `SUCCESS`.
3. Créer l'utilisateur SMTP : console SES > **SMTP settings** > bloc **IAM SMTP credentials** > **Create IAM
   credentials**, nom `tiko-ses-smtp`. Ne pas prendre **Mail Manager SMTP** : facturé à part, et il range le mot de
   passe dans son propre secret. Le mot de passe n'est affiché qu'une fois : garder la page ouverte jusqu'à l'étape 5.
4. Donner ses droits. En 2026, la console crée l'utilisateur et sa clé sans aucune autorisation d'envoi (constaté le
   2026-12-16 : ni groupe, ni politique). IAM > **Users** > `tiko-ses-smtp` > **Add permissions** > **Create inline
   policy** > JSON, nom `tiko-only-no-reply` : il ne peut envoyer que depuis `no-reply@maw3id.lat`, et le refus
   reste valable même si quelqu'un l'ajoute plus tard à un groupe plus large.

   ```json
   {
     "Version": "2012-10-17",
     "Statement": [
       {
         "Effect": "Allow",
         "Action": "ses:SendRawEmail",
         "Resource": "*",
         "Condition": {"StringEquals": {"ses:FromAddress": "no-reply@maw3id.lat"}}
       },
       {
         "Effect": "Deny",
         "Action": ["ses:SendEmail", "ses:SendRawEmail"],
         "Resource": "*",
         "Condition": {"StringNotEquals": {"ses:FromAddress": "no-reply@maw3id.lat"}}
       }
     ]
   }
   ```

5. Ranger les deux valeurs dans le secret existant, sans passer par un terminal, un fichier ou une messagerie :
   console Secrets Manager > `tiko/production/ses` > **Retrieve secret value** > **Edit**, remplir `TIKO_SMTP_USER`
   et `TIKO_SMTP_PASSWORD`, **Save**. AWS garde l'ancienne version vide en `AWSPREVIOUS` ; `session.sh` trouve toujours
   une seule version courante. Fermer ensuite la page de l'étape 3.
6. Si `infra/secrets/initialize.py` est relancé plus tard, ce sera avec `--mail ses` : sinon il refuse, car il trouve
   des identifiants alors qu'il attend un envoi désactivé.

**Sandbox :** tant qu'AWS n'a pas accepté la demande de sortie, le compte envoie 200 e-mails par jour, et seulement vers
des adresses vérifiées. Pour une démonstration : console SES > **Identities** > **Create identity** > **Email address**,
pour chaque destinataire. Les adresses restent dans la console, jamais dans Git.

### Vérifier

- Le domaine, sans cluster : envoyer un e-mail à une adresse vérifiée avec sa propre session AWS.

  ```powershell
  aws sesv2 send-email --profile tiko --from-email-address no-reply@maw3id.lat --destination "ToAddresses=<adresse vérifiée>" --content "Simple={Subject={Data=Test Tiko},Body={Text={Data=Test SES}}}"
  ```

  Dans le message reçu, l'en-tête `Authentication-Results` doit montrer `dkim=pass` et `dmarc=pass`.
- Le refus de l'étape 4, sans rien envoyer : le simulateur IAM doit répondre `allowed` pour `no-reply@maw3id.lat`
  et `explicitDeny` pour une autre adresse.

  ```powershell
  $user = aws iam get-user --profile tiko --user-name tiko-ses-smtp --query User.Arn --output text
  foreach ($from in "no-reply@maw3id.lat", "autre@maw3id.lat") { aws iam simulate-principal-policy --profile tiko --policy-source-arn $user --action-names ses:SendRawEmail --context-entries "ContextKeyName=ses:FromAddress,ContextKeyValues=$from,ContextKeyType=string" "ContextKeyName=aws:RequestedRegion,ContextKeyValues=eu-north-1,ContextKeyType=string" --query "EvaluationResults[0].EvalDecision" --output text }
  ```

- Les identifiants SMTP, pendant une session : une invitation d'Organization Service ou un e-mail de vérification de
  Keycloak arrive au destinataire vérifié. Si SES répond « not authorized », c'est la condition de l'étape 4 : la
  supprimer et le signaler.

## Audit (A2-6)

- Le trail CloudTrail `tiko-audit` (`infra/terraform/security`) enregistre qui a fait quoi dans le compte, toutes régions
  comprises, et les accès aux fichiers d'état Terraform.
- Les journaux sont signés, chiffrés et gardés 365 jours dans un bucket privé. Sans ce trail, AWS ne montre que les
  90 derniers jours.
- Pas de GuardDuty : le compte le refuse. C'est un écart à citer dans le rapport.

## Tags

Posés sur toutes les ressources par `default_tags` du fournisseur AWS, dans chaque racine :

| Tag | Valeur |
|---|---|
| `project` | `tiko` |
| `owner` | personne responsable de la ressource |
| `env` | `dev` |

## Socle permanent

Ces ressources de `bootstrap` et de `security` restent quand l'environnement est détruit (A2-9) :

| Ressource | Pourquoi elle reste | Coût |
|---|---|---|
| Bucket S3 de l'état Terraform | il contient l'état de toutes les autres racines | stockage de quelques Ko |
| Clé KMS de l'état | elle chiffre ce bucket | facturée au mois |
| Zone DNS Route 53 (si `domain_name` est renseigné) | recréée, elle changerait de serveurs de noms et casserait la délégation chez le registraire | 0,50 USD par mois |
| Domaine d'envoi SES et ses enregistrements DKIM | recréé, il faudrait attendre de nouveau sa vérification | gratuit (seuls les e-mails envoyés sont facturés) |
| Trail CloudTrail, son bucket et sa clé KMS (`security`) | il doit tracer aussi la création et la destruction de l'environnement | environ 1 USD par mois (clé KMS) |
| Budget `tiko-monthly` | il doit surveiller toutes les sessions | gratuit (budget sans action automatique) |
| Dépôts ECR `tiko/*` et leur clé KMS | les versions d'images écrites dans Git doivent rester valables d'une session à l'autre | environ 1 USD par mois (clé KMS), plus 0,10 USD par Go d'images |
