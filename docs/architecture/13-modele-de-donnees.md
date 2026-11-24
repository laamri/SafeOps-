# 13 · Modèle de données

**Ce qu'on a déjà vu** : ce que la purge supprime et ce qu'elle garde ([12-purge-et-donnees](12-purge-et-donnees.md)).

**Ce qu'on ajoute ici** : les tables elles-mêmes, une base par service. Construit à partir des migrations Flyway appliquées : platform **V10**, queue **V8**, appointment **V7**. Seules les colonnes clés sont montrées.

## Diagramme 1 : platform, organisations et personnes

```mermaid
erDiagram
    plan ||--o{ organization : "plan_code"
    organization ||--o{ site : "a"
    organization ||--o{ membership : "a"
    membership ||--o{ membership_site : "affectée à"
    site ||--o{ membership_site : "reçoit"
    membership ||--o{ email_verification : "vérifie"
    organization ||--o{ signup_session : "inscription"
    organization ||--o{ support_grant : "accès support"
    organization ||--o{ audit_log : "journal"

    plan {
        varchar code PK
        smallint rank
        int max_sites "NULL = illimité"
        int max_staff "NULL = illimité"
        text_array modules
        int monthly_price_minor "NULL = prix non décidé"
    }
    organization {
        uuid id PK
        varchar name
        varchar plan_code FK
        varchar status
        varchar suspension_reason "UNPAID ou MANUAL"
        date due_date
    }
    site {
        uuid id PK
        uuid organization_id FK
        varchar name
        bool read_only
    }
    membership {
        uuid id PK
        uuid organization_id FK
        varchar user_subject "id Keycloak"
        varchar email
        varchar role "ORG_ADMIN, MANAGER, AGENT"
        bool active
        bool read_only
    }
    membership_site {
        uuid membership_id PK
        uuid site_id PK
        uuid organization_id FK
    }
    email_verification {
        varchar token_hash PK
        uuid membership_id FK
        timestamptz used_at
    }
    signup_session {
        uuid id PK
        uuid organization_id FK
        varchar token_hash
    }
    support_grant {
        uuid id PK
        uuid organization_id FK
        timestamptz expires_at
        timestamptz revoked_at
    }
    audit_log {
        uuid id PK
        uuid organization_id FK
        varchar actor
        varchar code
        varchar detail
    }
```

## Diagramme 2 : platform, facturation et e-mails

```mermaid
erDiagram
    organization ||--|| subscription : "abonnement"
    organization ||--o{ invoice : "factures"
    organization ||--o{ payment : "paiements"
    payment ||--o{ payment_invoice : "paie"
    invoice ||--o{ payment_invoice : "payée par"
    organization ||--o{ status_history : "statuts"
    organization ||--o{ email_outbox : "e-mails"

    organization {
        uuid id PK
        varchar status
    }
    subscription {
        uuid organization_id PK
        varchar provider "STRIPE ou FAKE"
        date cancelled_on
        date grace_until
        timestamptz last_event_at "dernier webhook appliqué"
        timestamptz purged_at
    }
    invoice {
        uuid id PK
        uuid organization_id FK
        varchar number
        varchar status "OPEN, PAID, VOID"
        int amount_minor
        date due_date
    }
    payment {
        uuid id PK
        uuid organization_id FK
        varchar provider_ref
        varchar status "PENDING, SUCCEEDED, FAILED"
    }
    payment_invoice {
        uuid payment_id PK
        uuid invoice_id PK
    }
    status_history {
        uuid id PK
        uuid organization_id FK
        varchar event
        varchar from_status
        varchar to_status
        varchar actor
    }
    email_outbox {
        uuid id PK
        uuid organization_id FK
        varchar recipient
        varchar template
        varchar status "QUEUED, SENT, FAILED"
        int attempts
    }
    webhook_event {
        varchar event_id PK
        varchar outcome
        uuid organization_id "sans clé étrangère"
    }
```

## Diagramme 3 : queue-service (base tiko)

```mermaid
erDiagram
    establishment ||--o{ service_queue : "establishment_id, organization_id"
    establishment ||--o{ weekly_hours : "horaires"
    service_queue ||--o{ ticket : "queue_id, organization_id, site_id"

    establishment {
        varchar id PK
        varchar organization_id
        varchar site_id
        varchar name
    }
    service_queue {
        bigint id PK
        varchar establishment_id FK
        varchar organization_id
        varchar site_id
        varchar public_code "code du QR code"
        int last_number
        bool is_open
    }
    ticket {
        uuid id PK
        bigint queue_id FK
        varchar organization_id
        varchar site_id
        varchar status "WAITING, CALLED, SERVED, NO_SHOW, CANCELLED"
        varchar owner_name "donnée client"
        varchar customer_email "donnée client"
        varchar tracking_hash "SHA-256 du jeton"
        varchar device_hash
        bigint transferred_from
    }
    weekly_hours {
        bigint id PK
        varchar establishment_id FK
        smallint day_of_week
        time opens_at
        time closes_at
    }
```

## Diagramme 4 : appointment-service et les tables de messagerie

```mermaid
erDiagram
    appointment {
        uuid id PK
        varchar organization_id
        varchar site_id
        bigint queue_id "file de queue-service, autre base"
        varchar queue_code
        timestamptz starts_at
        varchar status "BOOKED, CANCELLED, COMPLETED, NO_SHOW"
        varchar customer_name "donnée client"
        varchar customer_email "donnée client"
        varchar manage_hash "SHA-256 du jeton"
        timestamptz reminder_sent_at
    }
    event_outbox {
        uuid id PK
        bigint seq "ordre de publication"
        varchar type
        int version
        varchar organization_id
        text payload
        timestamptz published_at "NULL = en attente"
        int attempts
        varchar last_error
    }
    processed_event {
        uuid event_id PK
        varchar consumer PK
        timestamptz processed_at
    }
```

## Comment le lire

- **Une base par service** : `platform`, `tiko` (queue-service) et `appointments`. Aucune clé étrangère ne traverse deux bases : `site_id`, `organization_id` et `queue_id` y sont des références logiques (texte), contrôlées par le code et la row-level security.
- Dans la base `tiko`, les clés étrangères sont **composites** : un ticket référence `(queue_id, organization_id, site_id)` de sa file, et une file `(establishment_id, organization_id)` de son établissement. Un ticket ne peut donc pas pointer vers la file d'une autre organisation.
- `event_outbox` et `processed_event` existent dans **les trois** bases, avec la même structure (diagramme 4).
- Tables de platform non dessinées : `platform_staff` (équipe du fournisseur), `notification_log` (avertissements déjà envoyés), `event_outbox`, `processed_event`, `flyway_schema_history`.
- Les données d'un client final ne sont que dans `ticket` (`owner_name`, `customer_email`), `appointment` (`customer_name`, `customer_email`) et, le temps d'un e-mail, `email_outbox.recipient` et `event_outbox.payload`.

## Pour la soutenance

« Chaque service possède sa base, versionnée par Flyway. Toutes les tables métier portent `organization_id`, et celles des services de terrain aussi `site_id`, ce qui permet à PostgreSQL de filtrer chaque ligne. Les données des clients finaux sont limitées à quatre colonnes, toutes supprimées par la purge. »
