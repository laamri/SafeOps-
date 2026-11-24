# 02 · Les services : les pièces déployées

**Ce qu'on a déjà vu** : Tiko vu comme une seule boîte, ses utilisateurs et Stripe/SMTP ([01-contexte](01-contexte.md)).

**Ce qu'on ajoute ici** : on ouvre la boîte : les conteneurs de `docker-compose.yml`, et qui appelle qui, en synchrone ou en asynchrone.

## Diagramme 1 : qui appelle qui

```mermaid
flowchart LR
    U([Navigateur]):::acteur
    FE[frontend<br/>nginx + React]:::front
    GW[api-gateway]:::service
    KC[Keycloak<br/>realm tiko]:::service
    PS[platform-service]:::service
    QS[queue-service]:::service
    AS[appointment-service]:::service
    PG[(PostgreSQL<br/>bases platform, tiko, appointments)]:::donnees
    MQ{{RabbitMQ<br/>exchange tiko.events}}:::broker
    ST[Stripe]:::externe
    SM[Serveur SMTP]:::externe

    U -->|pages| FE
    U -->|connexion PKCE| KC
    FE -->|/api/**| GW
    GW -->|clés JWKS| KC
    GW -->|/internal/context + /api/platform/**| PS
    GW -->|/api/queues, /api/tickets, /api/public/queues...| QS
    GW -->|/api/appointments, /api/public/booking...| AS
    QS -->|/internal/organizations/id/standing| PS
    AS -->|/internal/organizations/id/standing| PS
    AS -->|/internal/public-queues/code| QS
    PS -->|admin API : crée et supprime les comptes| KC
    PS -->|checkout| ST
    PS & QS & AS --> PG
    PS & QS & AS -.->|publient et consomment| MQ
    PS -.->|e-mails| SM

    classDef acteur fill:#fef3c7,stroke:#b45309,color:#111
    classDef front fill:#dbeafe,stroke:#1d4ed8,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef donnees fill:#f3f4f6,stroke:#374151,color:#111
    classDef broker fill:#ffedd5,stroke:#c2410c,color:#111
    classDef externe fill:#ffffff,stroke:#6b7280,stroke-dasharray:5 5,color:#111
```

## Diagramme 2 : les deux bibliothèques partagées

Ce ne sont pas des conteneurs : ce sont des JAR Maven inclus dans chaque service.

```mermaid
flowchart TB
    TC[[tiko-context<br/>contexte signé, filtre, RLS, modules, jetons publics, rate limit]]:::lib
    TM[[tiko-messaging<br/>outbox, relay, bus RabbitMQ, idempotence]]:::lib
    GW[api-gateway]:::service
    PS[platform-service]:::service
    QS[queue-service]:::service
    AS[appointment-service]:::service

    TC --- GW
    TC --- PS
    TC --- QS
    TC --- AS
    TM --- PS
    TM --- QS
    TM --- AS

    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef lib fill:#f3e8ff,stroke:#7e22ce,color:#111
```

## Comment le lire

- Seuls trois ports sont publiés sur la machine (en `127.0.0.1`) : `frontend`, `api-gateway` et `Keycloak`. PostgreSQL, RabbitMQ et les trois services restent sur le réseau interne `backend`.
- Le navigateur ne parle **jamais** directement à un service métier : tout passe par `api-gateway`, qui vérifie le jeton et ajoute le contexte signé (fichier [04](04-isolation-multi-tenant.md)).
- Les flèches pleines sont les appels dont un utilisateur attend la réponse (lire le **vrai** statut de l'organisation avant de créer un ticket ou un rendez-vous, par exemple). Les pointillés passent par RabbitMQ (fichier [11](11-messagerie-asynchrone.md)).
- Le webhook de Stripe entre par `api-gateway` (chemin public `/api/platform/webhooks/**`), il n'est pas dessiné pour garder le schéma lisible (fichier [10](10-facturation-et-paiement.md)).
- `api-gateway` utilise `tiko-context` pour signer le contexte ; les trois services l'utilisent pour le vérifier.

## Pour la soutenance

« Trois services métier, chacun avec sa propre base, derrière une passerelle unique. Tout ce qu'un utilisateur attend est synchrone ; le reste (e-mails, purge, audit) passe par RabbitMQ. Deux bibliothèques partagées évitent de réécrire la sécurité et la messagerie dans chaque service. »
