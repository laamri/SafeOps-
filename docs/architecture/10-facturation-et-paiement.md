# 10 · Facturation et paiement

**Ce qu'on a déjà vu** : les deux parcours des clients finaux, ticket et rendez-vous ([09-parcours-rendez-vous](09-parcours-rendez-vous.md)).

**Ce qu'on ajoute ici** : comment une organisation **paie** son abonnement, et pourquoi seul un webhook **signé** peut la rendre `ACTIVE` (fichier [05](05-cycle-de-vie-organisation.md)).

## Diagramme 1 : payer, puis le webhook

```mermaid
sequenceDiagram
    actor OA as ORG_ADMIN
    participant GW as api-gateway
    participant PS as platform-service
    participant PP as PaymentProvider (Stripe TEST ou Fake)
    participant DB as PostgreSQL (platform)

    OA->>GW: POST /api/platform/billing/checkout (ou /signup/{signupId}/checkout)
    GW->>PS: transmis
    PS->>DB: INSERT payment PENDING (puis la référence de la session : provider_ref)
    PS->>PP: ouvre une session de paiement
    PP-->>OA: page de paiement du fournisseur (la carte ne passe jamais par Tiko)
    OA->>PP: paie
    Note over OA,PS: revenir sur Tiko depuis la page de paiement ne change RIEN au statut
    PP->>GW: POST /api/platform/webhooks/{stripe ou fake} (corps brut + signature)
    GW->>PS: chemin public, aucun jeton
    PS->>PS: signature vérifiée sur le corps brut AVANT toute lecture
    alt signature fausse
        PS-->>PP: 400 INVALID_SIGNATURE (rien n'est stocké)
    else signature valide
        PS->>DB: une transaction : webhook_event, payment SUCCEEDED, factures payées, StatusMachine, event_outbox PaymentRecorded
        PS-->>PP: 200 outcome
    end
```

## Diagramme 2 : que devient un événement signé ?

```mermaid
flowchart TB
    E[Événement signé reçu]:::service
    D{event_id déjà vu ?}:::service
    T{checkout terminé ?}:::service
    P{paiement connu ?<br/>id + provider_ref}:::service
    PA{payé ?}:::service
    S{plus ancien que le dernier<br/>événement appliqué ?}:::service
    A{paiement déjà SUCCEEDED ?}:::service
    OK[APPLIED<br/>PAYMENT_RECEIVED vers ACTIVE]:::service
    DUP[DUPLICATE<br/>rien ne change]:::interdit
    IGN[IGNORED_UNKNOWN_TYPE<br/>IGNORED_UNKNOWN_PAYMENT<br/>IGNORED_NOT_PAID]:::interdit
    ST[IGNORED_STALE<br/>audit PAYMENT_TO_REVIEW]:::interdit
    AP[IGNORED_ALREADY_PAID]:::interdit

    E --> D
    D -->|oui : renvoi, rejeu| DUP
    D -->|non| T
    T -->|non| IGN
    T -->|oui| P
    P -->|non| IGN
    P -->|oui| PA
    PA -->|non| IGN
    PA -->|oui| S
    S -->|oui : arrivé dans le désordre| ST
    S -->|non| A
    A -->|oui| AP
    A -->|non| OK

    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef interdit fill:#fee2e2,stroke:#b91c1c,color:#111
```

## Comment le lire

- `PaymentProvider` a deux implémentations : `StripePaymentProvider` (mode TEST uniquement : une clé `sk_live_` est refusée au démarrage) et `FakePaymentProvider` (par défaut, sans clés ; sa page affiche SIMULATED et signe le même type d'événement). `platform.payments.provider=auto` prend Stripe seulement si ses deux clés sont présentes. Seule la route du fournisseur actif existe (`404` pour l'autre).
- **Doublons et rejeux** : `webhook_event.event_id` est la clé primaire, l'insertion `ON CONFLICT DO NOTHING` détecte un événement déjà reçu (`DUPLICATE`).
- **Désordre** : un événement plus ancien que `subscription.last_event_at` est ignoré (`IGNORED_STALE`) et signalé au fournisseur pour vérification humaine (`/api/platform/admin/payments-to-review`, puis `/resolve`).
- Tout se passe dans **une seule transaction** : soit le paiement, les factures, le statut et l'événement `PaymentRecorded` sont tous écrits, soit rien.
- Un paiement ne lève pas une suspension `MANUAL` : la transition n'est pas dans la table, le paiement est enregistré, le refus est audité.
- `PaymentRecorded` et `InvoiceIssued` partent dans l'outbox pour un futur connecteur comptable (Odoo, non construit : `docs/ODOO_HOOK.md`). La comptabilité ne change jamais un statut et ne peut pas ralentir un webhook.

## Pour la soutenance

« Le navigateur ne peut pas activer une organisation : seul un événement signé par le fournisseur de paiement le fait, vérifié sur le corps brut. Les doublons, les rejeux et les événements arrivés dans le désordre sont reconnus et n'appliquent jamais un paiement deux fois. »
