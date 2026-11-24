# 12 · Purge et données : ce qui part, ce qui reste

**Ce qu'on a déjà vu** : l'outbox, RabbitMQ et les consommateurs idempotents ([11-messagerie-asynchrone](11-messagerie-asynchrone.md)).

**Ce qu'on ajoute ici** : la **purge** d'une organisation résiliée, 90 jours après la résiliation, qui traverse les trois services par messages ; puis la liste de ce qui est supprimé et de ce qui est gardé, avec la raison.

## Diagramme 1 : la purge à travers les trois services

```mermaid
sequenceDiagram
    participant J as DailyJob (00:05)
    participant PS as platform-service
    participant KC as Keycloak
    participant MQ as RabbitMQ
    participant QS as queue-service
    participant AS as appointment-service

    J->>PS: organisation CANCELLED depuis 90 jours ?
    PS->>PS: une transaction : supprime ses données personnelles, renomme l'organisation, audit ORG_PURGED, outbox OrganizationPurgeRequested
    PS->>KC: après le commit : supprime les comptes qui n'appartiennent à aucune autre organisation
    PS-)MQ: OrganizationPurgeRequested
    MQ-)QS: queue.purge
    QS->>QS: contexte PURGE : supprime tickets, files, horaires, établissement
    QS-)MQ: OrganizationPurged (nombre de lignes supprimées, aucune donnée)
    MQ-)AS: appointment.purge
    AS->>AS: contexte PURGE : supprime les rendez-vous
    AS-)MQ: OrganizationPurged
    MQ-)PS: platform.purge : audit SERVICE_DATA_PURGED (une ligne par service)
```

## Diagramme 2 : supprimé ou gardé

```mermaid
flowchart LR
    subgraph Supprime["Supprimé"]
        P1[platform : site, membership, membership_site,<br/>email_verification, signup_session,<br/>email_outbox, notification_log]:::interdit
        P2[queue : ticket, service_queue,<br/>weekly_hours, establishment]:::interdit
        P3[appointment : appointment]:::interdit
        P4[Comptes Keycloak des membres<br/>événements publiés de l'organisation]:::interdit
    end
    subgraph Garde["Gardé, et pourquoi"]
        K1[organization renommée<br/>Organisation supprimée]:::donnees
        K2[invoice, payment, payment_invoice<br/>subscription : comptabilité]:::donnees
        K3[status_history, webhook_event<br/>preuves et litiges]:::donnees
        K4[audit_log, support_grant<br/>traçabilité]:::donnees
    end

    classDef donnees fill:#f3f4f6,stroke:#374151,color:#111
    classDef interdit fill:#fee2e2,stroke:#b91c1c,color:#111
```

## Comment le lire

- Le délai vient de `platform.billing.purge-days` (`PLATFORM_PURGE_DAYS`, 90 par défaut), compté depuis `subscription.cancelled_on`. `subscription.purged_at` marque une purge faite.
- Un service arrêté au moment de la purge la fait **à son retour** : la demande l'attend dans sa file. Une demande reçue deux fois ne purge qu'une fois (`processed_event`).
- Dans `queue-service` et `appointment-service`, la purge tourne avec le rôle `PURGE` : la row-level security ne lui ouvre **que** l'organisation purgée (policies `purge`).
- La réponse `OrganizationPurged` ne contient que des nombres (par exemple « queues 1, tickets 2 ») : la preuve de la purge sans aucune donnée personnelle.
- Le journal d'audit garde l'adresse e-mail des membres de l'équipe comme auteur des actions (`actor`) ; c'est une décision volontaire, écrite dans `docs/PURGE.md`. Aucune donnée d'un client final n'est gardée.
- La vérification sur la vraie pile (avant/après) est dans `docs/PURGE.md`.

## Pour la soutenance

« Quatre-vingt-dix jours après une résiliation, la plateforme supprime ses données personnelles et demande aux deux autres services de faire de même par messages. Les factures, les paiements et le journal d'audit restent, pour la comptabilité et la traçabilité, et chaque service confirme par un simple décompte. »
