# Architecture de Tiko : diagrammes progressifs

## Comment régénérer

Chaque diagramme est construit à partir du code, pas des anciens documents. Quand le code change,
ne mettez à jour que les fichiers concernés :

| Fichier | Construit à partir de |
|---|---|
| [01-contexte](01-contexte.md) | `docker-compose.yml`, `backend/platform-service/.../billing/provider/*`, `.../email/*` |
| [02-services](02-services.md) | `docker-compose.yml`, `frontend/nginx.conf`, `backend/api-gateway/src/main/resources/application.properties` (routes), `backend/tiko-context/.../HttpOrganizationStandingSource.java`, `HttpPublicSiteCards.java`, `backend/appointment-service/.../booking/QueueDirectory.java`, `pom.xml` de chaque service |
| [03-roles-et-visibilite](03-roles-et-visibilite.md) | `backend/tiko-context/.../TenantContext.java`, `TenantContextFilter.java`, `backend/platform-service/.../internal/InternalContextController.java`, `.../support/SupportAccess.java` |
| [04-isolation-multi-tenant](04-isolation-multi-tenant.md) | `TenantContextFilter.java`, `ContextSigner.java`, `TenantDataSource.java`, migrations `V*__*row_security*.sql`, tests `*IsolationTest.java`, `ModuleDeclarationTest.java` |
| [05-cycle-de-vie-organisation](05-cycle-de-vie-organisation.md) | `.../billing/StatusMachine.java`, `BillingCalendar.java`, `DailyJob.java`, `.../provider/ProviderService.java`, `application.properties` (`platform.billing.*`) |
| [06-plans-et-modules](06-plans-et-modules.md) | table `plan` (migrations platform), `backend/tiko-context/.../Module.java`, `ModuleInterceptor.java`, `.../organization/OrganizationService.java`, `.../billing/PlanChanges.java` |
| [07-inscription-et-authentification](07-inscription-et-authentification.md) | `.../signup/SignupService.java`, `SignupController.java`, `.../identity/KeycloakIdentityProvider.java`, `frontend/src/auth.ts`, `backend/api-gateway/.../JwtAuthenticationFilter.java`, `PlatformCallerContextResolver.java`, `keycloak/bootstrap.sh` |
| [08-parcours-client-file-attente](08-parcours-client-file-attente.md) | `backend/queue-service/.../domain/PublicQueueService.java`, `web/PublicController.java`, `backend/tiko-context/.../PublicTokens.java`, `RateLimiter.java` |
| [09-parcours-rendez-vous](09-parcours-rendez-vous.md) | `backend/appointment-service/.../booking/*`, `domain/ReminderJob.java` |
| [10-facturation-et-paiement](10-facturation-et-paiement.md) | `.../billing/WebhookService.java`, `WebhookController.java`, `PaymentApplication.java`, `provider/*` |
| [11-messagerie-asynchrone](11-messagerie-asynchrone.md) | `backend/tiko-messaging/*`, `.../messaging/*Consumer*.java`, `.../email/EmailDelivery.java`, migrations `*event_outbox*.sql`, `V9__email_delivery.sql` |
| [12-purge-et-donnees](12-purge-et-donnees.md) | `.../billing/Purge.java`, `backend/*/messaging/PurgeConsumer.java`, `docs/PURGE.md` |
| [13-modele-de-donnees](13-modele-de-donnees.md) | toutes les migrations Flyway (`backend/*/src/main/resources/db/migration/`) : platform jusqu'à V10, queue jusqu'à V8, appointment jusqu'à V7 |
| [14-securite-en-couches](14-securite-en-couches.md) | les fichiers 03 à 12 |
| [15-vue-d-ensemble](15-vue-d-ensemble.md) | les fichiers 01 à 14 |

Les écarts entre le code et les autres documents sont dans [DISCREPANCIES.md](DISCREPANCIES.md).
La répartition de la partie dev entre les 5 membres de l'équipe est dans [REPARTITION.md](REPARTITION.md).

## Le projet en un paragraphe

Tiko est un SaaS B2B multi-organisations pour gérer des files d'attente, des tickets et des
rendez-vous. Il y a trois niveaux : le **fournisseur** (l'équipe qui exploite Tiko : `SUPER_ADMIN`,
`SUPPORT`), les **organisations** clientes (une clinique, une agence… avec `ORG_ADMIN`, `MANAGER`,
`AGENT`, réparties sur des **sites**), et les **clients finaux**, qui n'ont pas de compte : ils
prennent un ticket en scannant un QR code ou réservent un rendez-vous. Le système est découpé en
trois services Spring Boot (plateforme, files d'attente, rendez-vous) derrière une passerelle,
avec Keycloak pour l'identité, PostgreSQL (une base par service, isolée par row-level security)
et RabbitMQ pour ce qui peut se faire un peu plus tard (e-mails, purge, audit, comptabilité).

## Schéma global (pour la présentation)

![Schéma de conception global de Tiko](schema-global.svg)

Version image pour les diapositives : [schema-global.png](schema-global.png).

## Ordre de lecture

Chaque fichier ajoute **une seule idée** au précédent.

1. [Contexte](01-contexte.md) : qui utilise Tiko
2. [Services](02-services.md) : les pièces déployées et qui appelle qui
3. [Rôles et visibilité](03-roles-et-visibilite.md) : qui voit quoi
4. [Isolation multi-tenant](04-isolation-multi-tenant.md) : comment une organisation ne voit jamais une autre
5. [Cycle de vie d'une organisation](05-cycle-de-vie-organisation.md) : les statuts et leurs règles
6. [Plans et modules](06-plans-et-modules.md) : ce que chaque offre permet
7. [Inscription et authentification](07-inscription-et-authentification.md)
8. [Parcours client : file d'attente](08-parcours-client-file-attente.md)
9. [Parcours client : rendez-vous](09-parcours-rendez-vous.md)
10. [Facturation et paiement](10-facturation-et-paiement.md)
11. [Messagerie asynchrone](11-messagerie-asynchrone.md)
12. [Purge et données](12-purge-et-donnees.md)
13. [Modèle de données](13-modele-de-donnees.md)
14. [Sécurité en couches](14-securite-en-couches.md)
15. [Vue d'ensemble et glossaire](15-vue-d-ensemble.md)

## Légende (la même dans tous les fichiers)

```mermaid
flowchart LR
    A([Acteur humain]):::acteur
    F[Interface web]:::front
    S[Service backend]:::service
    L[[Bibliothèque partagée]]:::lib
    D[(Base de données)]:::donnees
    B{{Broker de messages}}:::broker
    E[Système externe]:::externe
    X[Interdit / refusé]:::interdit
    A -->|appel synchrone : on attend la réponse| S
    S -.->|message asynchrone : traité plus tard| B

    classDef acteur fill:#fef3c7,stroke:#b45309,color:#111
    classDef front fill:#dbeafe,stroke:#1d4ed8,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef lib fill:#f3e8ff,stroke:#7e22ce,color:#111
    classDef donnees fill:#f3f4f6,stroke:#374151,color:#111
    classDef broker fill:#ffedd5,stroke:#c2410c,color:#111
    classDef externe fill:#ffffff,stroke:#6b7280,stroke-dasharray:5 5,color:#111
    classDef interdit fill:#fee2e2,stroke:#b91c1c,color:#111
```

- **Flèche pleine** : appel synchrone (REST), l'appelant attend la réponse.
- **Flèche en pointillés** : message asynchrone (RabbitMQ), traité un peu plus tard.
- Les noms de services, de tables et d'endpoints sont ceux du code, en anglais.
