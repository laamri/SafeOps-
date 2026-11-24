# 11 · Messagerie asynchrone : outbox, RabbitMQ, idempotence

**Ce qu'on a déjà vu** : le paiement par webhook signé, qui écrit un événement `PaymentRecorded` dans la même transaction ([10-facturation-et-paiement](10-facturation-et-paiement.md)).

**Ce qu'on ajoute ici** : le chemin de ces événements : la table `event_outbox`, le relais vers RabbitMQ, des consommateurs idempotents, les nouvelles tentatives et la file des messages morts (dead-letter queue). Puis le cas des e-mails, et ce qui se passe quand le broker est en panne.

## Diagramme 1 : le voyage d'un événement

```mermaid
flowchart LR
    TX[Transaction du service<br/>ses écritures + INSERT event_outbox]:::service
    OB[(event_outbox<br/>published_at NULL)]:::donnees
    RL[[OutboxRelay<br/>chaque seconde, ordre seq<br/>FOR UPDATE SKIP LOCKED]]:::lib
    EX{{exchange tiko.events<br/>topic, clé = type d'événement}}:::broker
    Q{{file Q<br/>ex. platform.email}}:::broker
    CO[Consommateur<br/>processed_event + ses écritures<br/>dans UNE transaction, puis ACK]:::service
    RT{{Q.retry<br/>délai = expiration du message}}:::broker
    DLQ{{Q.dlq<br/>après la dernière tentative}}:::broker
    PE[(processed_event<br/>event_id + consumer)]:::donnees

    TX --> OB
    RL -->|lit les lignes en attente| OB
    RL -.->|publie, confirmation du broker| EX
    EX -.-> Q
    Q -.-> CO
    CO --> PE
    CO -.->|échec : nouvelle tentative| RT
    RT -.->|le délai expire| Q
    CO -.->|5 échecs| DLQ

    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef lib fill:#f3e8ff,stroke:#7e22ce,color:#111
    classDef donnees fill:#f3f4f6,stroke:#374151,color:#111
    classDef broker fill:#ffedd5,stroke:#c2410c,color:#111
```

## Diagramme 2 : les files et leurs consommateurs

```mermaid
flowchart LR
    PS[platform-service]:::service
    QS[queue-service]:::service
    AS[appointment-service]:::service
    EX{{tiko.events}}:::broker
    E1{{platform.email<br/>EmailQueued}}:::broker
    E2{{platform.email-requests<br/>EmailRequested}}:::broker
    E3{{platform.audit<br/>AuditRecorded}}:::broker
    E4{{platform.purge<br/>OrganizationPurged}}:::broker
    E5{{queue.purge<br/>OrganizationPurgeRequested}}:::broker
    E6{{appointment.purge<br/>OrganizationPurgeRequested}}:::broker
    OD[Futur connecteur comptable<br/>InvoiceIssued, PaymentRecorded]:::externe

    PS & QS & AS -.-> EX
    EX -.-> E1 & E2 & E3 & E4 -.-> PS
    EX -.-> E5 -.-> QS
    EX -.-> E6 -.-> AS
    EX -.->|aucune file aujourd'hui| OD

    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef broker fill:#ffedd5,stroke:#c2410c,color:#111
    classDef externe fill:#ffffff,stroke:#6b7280,stroke-dasharray:5 5,color:#111
```

## Diagramme 3 : un e-mail

```mermaid
stateDiagram-v2
    [*] --> QUEUED : email_outbox + EmailQueued dans la même transaction
    QUEUED --> SENT : envoyé (SMTP, ou simulé en mode fake)
    QUEUED --> QUEUED : échec, nouvelle tentative (30 s, puis x3, 30 min au plus)
    QUEUED --> FAILED : 5e échec, visible dans la console, message en platform.email.dlq
    FAILED --> QUEUED : Renvoyer (POST /api/platform/admin/emails/id/resend, audit EMAIL_RESENT)
    SENT --> [*]
```

## Diagramme 4 : le broker est en panne

```mermaid
sequenceDiagram
    actor U as Utilisateur
    participant PS as platform-service
    participant DB as event_outbox
    participant MQ as RabbitMQ (arrêté)

    U->>PS: POST /api/platform/signup
    PS->>DB: organisation + e-mail + événement EmailQueued (une transaction)
    PS-->>U: 201 : l'inscription marche sans le broker
    loop chaque seconde
        PS->>MQ: OutboxRelay essaie de publier
        MQ--xPS: connexion refusée
        PS->>DB: attempts + 1, last_error
    end
    Note over MQ: RabbitMQ redémarre
    PS->>MQ: publie tout ce qui attendait, du plus ancien au plus récent
    MQ-)PS: EmailQueued : l'e-mail passe à SENT
```

## Comment le lire

- **Outbox transactionnelle** : l'événement est écrit dans la base du service, dans la **même transaction** que le travail métier. Soit les deux sont écrits, soit aucun. RabbitMQ peut être arrêté : rien ne bloque une inscription, un webhook ou un ticket.
- **Au moins une fois** : un événement peut être publié ou livré deux fois. Chaque consommateur enregistre `event_id` dans `processed_event` dans la même transaction que son travail ; la deuxième fois, il ne fait rien. Si un consommateur plante avant l'ACK, le message revient et `processed_event` le rend sans effet.
- **Nouvelles tentatives** : 5 tentatives par défaut (2 s, puis x3, 5 min au plus), 5 pour les e-mails (`platform.email.max-attempts`, 30 s puis x3, 30 min au plus). Les en-têtes `x-tiko-attempt` et `x-tiko-error` voyagent avec le message. Un événement inapplicable (organisation inconnue, modèle interdit) est journalisé et abandonné, pas retenté.
- **Enveloppe** de chaque événement : `id`, `type`, `version`, `organization_id`, `occurred_at`, `payload`. Seul `EmailRequested` transporte des données d'un client (destinataire et valeurs du modèle), et seulement ce dont l'e-mail a besoin.
- La table `event_outbox` est protégée par la row-level security : tout le monde peut **ajouter** une ligne, seul le relais (`OUTBOX_RELAY`) la lit, la marque et la supprime (un jour après publication).
- Commandes pour inspecter un message bloqué : `docs/MESSAGING.md`.

## Pour la soutenance

« Ce qui peut attendre passe par une outbox transactionnelle : l'événement est enregistré avec le travail, puis un relais le publie vers RabbitMQ. Les consommateurs sont idempotents, les échecs sont retentés un nombre limité de fois, puis isolés dans une file de messages morts. Une panne du broker ne bloque aucun utilisateur. »
