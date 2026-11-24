# 05 · Cycle de vie d'une organisation : les statuts

**Ce qu'on a déjà vu** : comment chaque requête est limitée à une organisation et à ses sites ([04-isolation-multi-tenant](04-isolation-multi-tenant.md)).

**Ce qu'on ajoute ici** : le **statut** de l'organisation, qui décide si elle peut encore écrire. Une seule machine à états (`StatusMachine`) le change, avec une table de transitions autorisées.

## Diagramme 1 : le cycle normal (paiement et retard)

```mermaid
stateDiagram-v2
    state "SUSPENDED (UNPAID)" as SUSPENDED_UNPAID
    [*] --> PENDING_PAYMENT : inscription
    PENDING_PAYMENT --> ACTIVE : PAYMENT_RECEIVED (webhook signé)
    ACTIVE --> PAST_DUE : DUE_DATE_UNPAID (tâche quotidienne, jour D)
    PAST_DUE --> ACTIVE : PAYMENT_RECEIVED
    PAST_DUE --> SUSPENDED_UNPAID : GRACE_EXPIRED (tâche quotidienne, D+3)
    SUSPENDED_UNPAID --> ACTIVE : PAYMENT_RECEIVED
    SUSPENDED_UNPAID --> PAST_DUE : GRACE_EXTENDED (SUPER_ADMIN)
    ACTIVE --> CANCELLED : PERIOD_END_CANCELLATION
    PAST_DUE --> CANCELLED : PERIOD_END_CANCELLATION
    SUSPENDED_UNPAID --> CANCELLED : PERIOD_END_CANCELLATION
    CANCELLED --> [*] : purge 90 jours plus tard
```

## Diagramme 2 : la suspension manuelle

```mermaid
stateDiagram-v2
    state "SUSPENDED (MANUAL)" as SUSPENDED_MANUAL
    state "SUSPENDED (UNPAID)" as SUSPENDED_UNPAID
    ACTIVE --> SUSPENDED_MANUAL : SUSPEND_MANUAL (SUPER_ADMIN)
    PAST_DUE --> SUSPENDED_MANUAL : SUSPEND_MANUAL
    SUSPENDED_UNPAID --> SUSPENDED_MANUAL : SUSPEND_MANUAL
    SUSPENDED_MANUAL --> ACTIVE : LIFT_MANUAL, rien n'est dû
    SUSPENDED_MANUAL --> PAST_DUE : LIFT_MANUAL, en retard mais en délai de grâce
    SUSPENDED_MANUAL --> SUSPENDED_UNPAID : LIFT_MANUAL, délai de grâce dépassé
    SUSPENDED_MANUAL --> CANCELLED : PERIOD_END_CANCELLATION
```

## Diagramme 3 : le calendrier d'une échéance

```mermaid
flowchart LR
    W[D-2<br/>facture du mois<br/>e-mail d'avertissement]:::service
    D[D, le 1er du mois<br/>impayé : PAST_DUE<br/>accès complet + bandeau]:::service
    G[D+2<br/>dernier jour de grâce]:::service
    S[D+3<br/>SUSPENDED UNPAID<br/>plus aucune écriture]:::interdit
    C[Fin de période<br/>après résiliation :<br/>CANCELLED]:::service
    P[CANCELLED + 90 jours<br/>purge]:::interdit

    W --> D --> G --> S
    C --> P

    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef interdit fill:#fee2e2,stroke:#b91c1c,color:#111
```

## Comment le lire

- **Trois déclencheurs seulement** : le webhook signé du fournisseur de paiement (`PAYMENT_RECEIVED`), la tâche quotidienne `DailyJob` (tous les jours à 00:05, heure de Casablanca), et les actions d'un `SUPER_ADMIN` (`/api/platform/admin/organizations/{id}/suspend`, `/lift`, `/extend-grace`). Aucun écran et aucun service métier n'écrit le statut : un trigger de la base le refuse hors du contexte `PLATFORM`.
- Une transition absente de la table est **refusée** et écrite au journal d'audit avec le code `TRANSITION_REFUSED`. Chaque changement est écrit dans `status_history` et dans `audit_log` (`STATUS_CHANGED`).
- Les règles de dates : `platform.billing.warning-days=2` (D-2), `grace-days=2` (dernier jour de grâce D+2, suspension le lendemain, D+3), `purge-days=90`. Le premier mois est facturé au prorata, puis chaque mois le 1er.
- **Ce que fait une suspension MANUAL** : comme toute suspension, le garde central refuse toute écriture (`403 ORG_SUSPENDED`), sauf la facturation (`/api/platform/billing/**`). Les clients finaux reçoivent la réponse neutre `UNAVAILABLE`, et les tickets existants passent en lecture seule. Différence avec `UNPAID` : **un paiement ne la lève pas** ; seul un `SUPER_ADMIN` la lève, et le statut suit alors ce qui est dû.
- `PAST_DUE` garde l'accès complet (`organizationUsable()` accepte `ACTIVE` et `PAST_DUE`).

## Pour la soutenance

« Le statut est la seule source de vérité sur le droit d'une organisation à travailler. Il ne change qu'à travers une machine à états avec une table explicite de transitions, déclenchée par trois sources : le webhook signé, la tâche quotidienne, ou un super-administrateur. Toute transition non prévue est refusée et tracée. »

## A vérifier

- Aucune transition ne sort de `PENDING_PAYMENT` à part le paiement : le code ne prévoit pas d'expiration d'une inscription jamais payée.
