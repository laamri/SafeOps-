# 15 · Vue d'ensemble et glossaire

**Ce qu'on a déjà vu** : toutes les couches de sécurité sur une image ([14-securite-en-couches](14-securite-en-couches.md)).

**Ce qu'on ajoute ici** : un dernier schéma qui relie tout, avec les mêmes noms et les mêmes couleurs, et un glossaire de chaque terme utilisé.

## Diagramme : Tiko en une image

```mermaid
flowchart LR
    P([Fournisseur<br/>SUPER_ADMIN, SUPPORT]):::acteur
    O([Organisation<br/>ORG_ADMIN, MANAGER, AGENT]):::acteur
    C([Client final<br/>jeton haché]):::acteur
    FE[frontend]:::front
    KC[Keycloak<br/>qui est-ce ?]:::service
    GW[api-gateway<br/>JWT + contexte signé]:::service
    PS[platform-service<br/>organisations, statuts, plans,<br/>facturation, e-mails, audit]:::service
    QS[queue-service<br/>files, tickets]:::service
    AS[appointment-service<br/>rendez-vous]:::service
    PG[(PostgreSQL<br/>3 bases, row-level security)]:::donnees
    MQ{{RabbitMQ<br/>outbox, retries, DLQ}}:::broker
    ST[Stripe TEST]:::externe
    SM[SMTP]:::externe

    P & O & C --> FE
    FE --> GW
    O --> KC
    GW --> KC
    GW --> PS & QS & AS
    QS & AS -->|vrai statut| PS
    PS & QS & AS --> PG
    PS & QS & AS -.->|e-mails, purge, audit, comptabilité| MQ
    PS --> ST
    ST -->|webhook signé| GW
    PS -.-> SM

    classDef acteur fill:#fef3c7,stroke:#b45309,color:#111
    classDef front fill:#dbeafe,stroke:#1d4ed8,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef donnees fill:#f3f4f6,stroke:#374151,color:#111
    classDef broker fill:#ffedd5,stroke:#c2410c,color:#111
    classDef externe fill:#ffffff,stroke:#6b7280,stroke-dasharray:5 5,color:#111
```

Version détaillée pour la présentation, avec les couches de sécurité et la légende :

![Schéma de conception global de Tiko](schema-global.svg)

## Comment le lire

- De gauche à droite : les trois niveaux d'utilisateurs, une seule entrée (`api-gateway`), trois services qui possèdent chacun leur base, et RabbitMQ pour ce qui peut attendre.
- Les flèches pleines sont ce qu'un utilisateur attend ; les pointillés, ce qui se fait un peu plus tard sans jamais bloquer personne.
- Le fournisseur se connecte aussi avec Keycloak (non dessiné pour alléger) ; les clients finaux n'ont jamais de compte.

## Pour la soutenance

« Tiko, c'est trois services derrière une passerelle unique : l'identité vient de Keycloak, les droits de la base de la plateforme, l'isolation de PostgreSQL lui-même, et tout ce qui peut attendre passe par une outbox et RabbitMQ. »

## Glossaire

| Terme | Définition en une ligne |
|---|---|
| `AGENT` | membre d'une organisation qui travaille au guichet de ses sites. |
| `api-gateway` | seule entrée des appels API : vérifie le JWT et signe le contexte de l'appelant. |
| `appointment-service` | service des rendez-vous (réservation publique et gestion par l'équipe). |
| Audit (`audit_log`) | journal des actions d'une organisation, lisible par elle (module `AUDIT` pour la page dédiée). |
| `CANCELLED` | statut d'une organisation résiliée, à la fin de sa période payée. |
| Contexte signé | en-têtes `X-Auth-*` (organisation, rôle, sites, modules) signés HMAC-SHA256 par la passerelle. |
| D, D-2, D+3 | jour d'échéance (le 1er du mois), jour de l'avertissement, jour de la suspension. |
| Dead-letter queue (`Q.dlq`) | file où finit un message après sa dernière tentative. |
| `DailyJob` | tâche quotidienne (00:05, Casablanca) : factures, retards, suspensions, résiliations, purges. |
| Endpoint-discovery test | test qui liste tous les endpoints et échoue si l'un n'a pas de cas d'attaque. |
| `EmailQueued`, `EmailRequested` | événements d'e-mail : à envoyer (platform) et demandé par un autre service. |
| Fail closed | si la plateforme ne répond pas, on refuse au lieu d'accepter. |
| `FakePaymentProvider` | faux fournisseur de paiement par défaut, sans clés, qui signe ses événements. |
| Idempotent | traiter deux fois le même message a le même effet qu'une fois (`processed_event`). |
| `IGNORED_STALE` | événement de paiement plus ancien que le dernier appliqué : ignoré et signalé. |
| JWKS | clés publiques de Keycloak servant à vérifier la signature des JWT. |
| JWT | jeton de connexion émis par Keycloak (RS256, audience `tiko-api`). |
| Keycloak | serveur d'identité : il dit qui est l'utilisateur, rien de plus. |
| `MANAGER` | membre qui gère les files et l'équipe de ses sites (module `MANAGER_ROLE`). |
| `MODULE_LOCKED` | erreur 403 : la fonction n'est pas dans le plan. |
| Module | option d'un plan : `MANAGER_ROLE`, `TICKET_TRANSFER`, `BRANDING`, `EXPORT`, `REMINDERS`, `FULL_STATS`, `AUDIT`. |
| `ORG_ADMIN` | administrateur d'une organisation, affecté à tous ses sites. |
| Organisation (tenant) | client B2B de Tiko, avec ses sites, son équipe et son abonnement. |
| Outbox transactionnelle (`event_outbox`) | table où un événement est écrit dans la même transaction que le travail. |
| `OutboxRelay` | tâche qui publie chaque seconde les événements en attente vers RabbitMQ. |
| `PAST_DUE` | statut d'une organisation en retard de paiement, avec accès complet. |
| `PaymentProvider` | interface du paiement : `StripePaymentProvider` ou `FakePaymentProvider`. |
| `PENDING_PAYMENT` | statut d'une organisation inscrite qui n'a pas encore payé. |
| PKCE | protection de la connexion du navigateur auprès de Keycloak (S256). |
| Plan | offre `ESSENTIEL`, `PRO` ou `MULTI_SITES` : limites de sites et d'équipe, modules. |
| `PLAN_LIMIT` | erreur 409 : limite de sites ou de membres du plan atteinte. |
| `platform-service` | service des organisations, membres, plans, statuts, facturation, e-mails et audit. |
| Purge | suppression des données personnelles 90 jours après la résiliation. |
| `queue-service` | service des files d'attente et des tickets. |
| RabbitMQ | broker de messages, exchange `tiko.events`. |
| Rate limit | nombre maximal de requêtes par IP ou par file dans un intervalle. |
| Row-level security (RLS) | règles PostgreSQL qui filtrent chaque ligne selon le contexte de la connexion. |
| Site | lieu d'une organisation (`site_id`) ; un membre ne voit que ses sites. |
| `StatusMachine` | machine à états, seule à changer le statut d'une organisation. |
| `SUPER_ADMIN` | membre du fournisseur : console, suspension manuelle, délai de grâce. |
| `SUPPORT` | membre du fournisseur en lecture ; voit une organisation seulement avec un accès support. |
| Accès support (`support_grant`) | autorisation de 24 h (72 au plus) donnée par un `ORG_ADMIN`, auditée. |
| `SUSPENDED` | statut sans écriture possible, raison `UNPAID` (impayé) ou `MANUAL` (fournisseur). |
| `TenantContextFilter` | garde central de chaque service : signature, statut, lecture seule. |
| `tiko-context` | bibliothèque partagée de sécurité (contexte, filtre, RLS, modules, jetons). |
| `tiko-messaging` | bibliothèque partagée de messagerie (outbox, relais, bus, idempotence). |
| `UNAVAILABLE` | réponse neutre donnée à un client final quand l'organisation ne peut pas travailler. |
| Webhook | appel du fournisseur de paiement vers Tiko pour annoncer un paiement, signé. |
