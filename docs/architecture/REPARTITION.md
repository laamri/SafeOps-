# Répartition de la partie dev entre 5 personnes

Chaque personne maîtrise une partie du projet et l'explique devant le professeur. Les parties suivent les fichiers de ce dossier : chacun y trouve ses diagrammes et une phrase « Pour la soutenance ». Ordre de passage : 1, 2, 3, 4, 5, puis la personne 1 conclut avec le fichier 15. Retour à l'[index](README.md).

## Personne 1 : vue d'ensemble, passerelle et connexion

**Elle explique** : qui utilise Tiko, les conteneurs et qui appelle qui, l'inscription et la connexion avec Keycloak.

- **Diagrammes** : [01](01-contexte.md), [02](02-services.md), [07](07-inscription-et-authentification.md), le diagramme 1 du [13](13-modele-de-donnees.md) (organisations et personnes), et le [15](15-vue-d-ensemble.md) pour conclure.
- **Code à lire** : `docker-compose.yml`, `backend/api-gateway/` (`JwtAuthenticationFilter`, `PlatformCallerContextResolver`, routes dans `application.properties`), `keycloak/bootstrap.sh`, `frontend/src/auth.ts`, `backend/platform-service/.../signup/SignupService.java`.
- **Questions probables** : pourquoi une passerelle unique ? Pourquoi Keycloak ne gère-t-il pas les rôles ? Que se passe-t-il si l'inscription échoue après la création du compte Keycloak ?
- **Démo** : une inscription.

## Personne 2 : sécurité, isolation et rôles

**Elle explique** : comment une organisation ne voit jamais une autre (contexte signé, filtre central, row-level security), les rôles et l'accès support.

- **Diagrammes** : [03](03-roles-et-visibilite.md), [04](04-isolation-multi-tenant.md), [14](14-securite-en-couches.md).
- **Code à lire** : `backend/tiko-context/` (`TenantContext`, `TenantContextFilter`, `ContextSigner`, `TenantDataSource`), les migrations `*row_security*.sql`, `backend/platform-service/.../support/SupportAccess.java`, `.../internal/InternalContextController.java`, le test `EndpointIsolationTest.java`.
- **Questions probables** : que se passe-t-il si un développeur oublie un filtre dans une requête ? Peut-on forger les en-têtes `X-Auth-*` ? Le fournisseur peut-il lire les données d'un client ?
- **À préparer** : le point « A vérifier » du fichier 03 sur l'accès support, qui laisse probablement lire les noms des clients.
- **Démo** : un en-tête `X-Auth-*` forgé, refusé en 401.

## Personne 3 : statuts, plans et facturation

**Elle explique** : le cycle de vie d'une organisation, les plans et modules, le paiement par webhook signé.

- **Diagrammes** : [05](05-cycle-de-vie-organisation.md), [06](06-plans-et-modules.md), [10](10-facturation-et-paiement.md), le diagramme 2 du [13](13-modele-de-donnees.md) (tables de facturation).
- **Code à lire** : `backend/platform-service/.../billing/` (`StatusMachine`, `BillingCalendar`, `DailyJob`, `WebhookService`, `PaymentApplication`, `PlanChanges`, `provider/`), `backend/tiko-context/.../Module.java`, `ModuleInterceptor.java`.
- **Questions probables** : pourquoi le retour du navigateur ne suffit-il pas pour activer une organisation ? Comment sont gérés les doublons et les événements dans le désordre ? Quelle différence entre une suspension UNPAID et une suspension MANUAL ?
- **Démo** : le faux paiement qui fait passer l'organisation en `ACTIVE`.

## Personne 4 : parcours des clients finaux (files et rendez-vous)

**Elle explique** : le QR code, le ticket et son suivi, la réservation d'un rendez-vous, les jetons hachés et les limites anti-abus.

- **Diagrammes** : [08](08-parcours-client-file-attente.md), [09](09-parcours-rendez-vous.md), les diagrammes 3 et 4 du [13](13-modele-de-donnees.md) (bases `tiko` et `appointments`).
- **Code à lire** : `backend/queue-service/` (`PublicQueueService`, `QueueService`, `Ticket.java`, `PublicController`), `backend/appointment-service/` (`PublicBookingService`, `ReminderJob`), `backend/tiko-context/.../PublicTokens.java`, `RateLimiter.java`.
- **Questions probables** : comment un client sans compte retrouve-t-il son ticket ? Pourquoi stocker seulement le hash du jeton ? Pourquoi le message `UNAVAILABLE` ne donne-t-il pas la raison ?
- **Démo** : un ticket pris par QR code, puis suivi.

## Personne 5 : messagerie asynchrone, e-mails et purge

**Elle explique** : l'outbox transactionnelle, RabbitMQ, l'idempotence, les tentatives et la dead-letter queue, les e-mails, puis la purge à 90 jours.

- **Diagrammes** : [11](11-messagerie-asynchrone.md), [12](12-purge-et-donnees.md).
- **Code à lire** : `backend/tiko-messaging/` (`Outbox`, `OutboxRelay`, `ProcessedEvents`, `RabbitMessageBus`), `backend/platform-service/.../email/`, `.../billing/Purge.java`, les `PurgeConsumer.java` de `queue-service` et `appointment-service`, `docs/MESSAGING.md`, `docs/PURGE.md`.
- **Questions probables** : que se passe-t-il si RabbitMQ tombe ? Et si un message arrive deux fois ? Pourquoi garder les factures et le journal d'audit après la purge ?
- **Démo** : arrêter RabbitMQ, s'inscrire quand même, puis voir l'e-mail partir au redémarrage.

## Pour tout le monde

- Environ 5 à 7 minutes par personne. Démos sur la pile lancée avec `scripts/start.sh`.
- Chacun doit savoir répondre à deux questions transversales :
  - pourquoi le statut de l'organisation est-il vérifié en synchrone, mais les e-mails envoyés en asynchrone ?
  - quels sont les trois verrous de l'isolation ? (la passerelle, le filtre central, la row-level security)
- Les écarts entre le code et les anciens documents sont dans [DISCREPANCIES.md](DISCREPANCIES.md) : à lire avant de citer un ancien document.
