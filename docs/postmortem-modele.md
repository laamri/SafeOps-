# Postmortem : <titre court de l'incident>

> Modèle vide. Un postmortem **ne cherche pas de coupable**. On décrit des faits, des systèmes et des décisions prises avec les informations du moment, pas des fautes de personnes. Aucune valeur de secret (mot de passe, jeton, webhook) dans ce document.

| Champ | Valeur |
|---|---|
| Identifiant (ticket) | |
| Date de l'incident | |
| Rédigé par | |
| Relu par | |
| Statut | brouillon / relu / clos |
| Runbook utilisé | (par exemple `docs/runbook-shell-suspect.md`) |

## 1. Résumé

<Trois à cinq phrases : ce qui s'est passé, l'impact, comment cela s'est terminé.>

## 2. Impact

- Services ou pods touchés :
- Namespaces :
- Données exposées ou modifiées : (oui / non / à confirmer)
- Utilisateurs touchés :

## 3. Chronologie (heures UTC)

| Heure | Événement | Source (Falco, Wazuh, Loki, Mimir, humain) |
|---|---|---|
| | Début de l'activité suspecte | |
| | Première alerte (détection) | |
| | Prise en compte par une personne | |
| | Confinement (label `quarantine=true`, etc.) | |
| | Éradication (redéploiement depuis Git) | |
| | Retour à la normale vérifié | |

## 4. Mesures de temps

| Mesure | Définition | Valeur |
|---|---|---|
| Temps de détection | début de l'activité → première alerte | |
| Temps de prise en compte | première alerte → première action humaine | |
| Temps de confinement | première alerte → confinement effectif | |
| Temps de réponse total | première alerte → retour à la normale vérifié | |

## 5. Cause

- Cause directe :
- Causes contributives (techniques, organisationnelles) :
- Ce qui reste inconnu (« à confirmer ») :

## 6. Ce qui a bien marché

-

## 7. Ce qui a moins bien marché

-

## 8. Où nous avons eu de la chance

-

## 9. Actions d'amélioration

| # | Action | Type (détection, prévention, réponse, documentation) | Responsable | Échéance | Ticket |
|---|---|---|---|---|---|
| 1 | | | | | |

## 10. Preuves conservées

| Preuve | Emplacement | Heure |
|---|---|---|
| Requêtes LogQL exportées | | |
| Alertes Wazuh (identifiants de règle et heures) | | |
| Description du pod (`kubectl get pod … -o yaml`) | | |
