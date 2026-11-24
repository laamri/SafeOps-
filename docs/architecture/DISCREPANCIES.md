# Écarts entre le code et les documents

Relevés en construisant les diagrammes (24/11/2026, branche `feature/tiko-v2-backend`). **Le code fait foi.** Aucun fichier listé ici n'a été modifié : ce document ne fait que les signaler. Retour à l'[index](README.md).

## Documents en retard sur le code

| Document | Ce qu'il dit | Ce que fait le code |
|---|---|---|
| `README.md`, schéma du haut | aucun broker de messages | RabbitMQ fait partie de la pile (`docker-compose.yml`, service `rabbitmq`), utilisé par les trois services (fichier [11](11-messagerie-asynchrone.md)). |
| `README.md`, « E-mail » | e-mails encore simulés ; « un vrai expéditeur remplacera `OutboxEmailSender` » | un expéditeur SMTP existe (`SmtpMailTransport`, `PLATFORM_EMAIL_MODE=smtp`) ; les e-mails passent par RabbitMQ, avec nouvelles tentatives et état `FAILED`. Le mode simulé reste le défaut. |
| `README.md`, « Customer pages… PROTOTYPE » | les pages client et la console fournisseur tournent sur un store prototype | ces écrans appellent la vraie API ; `frontend/src/connected.test.ts` vérifie qu'aucun écran connecté n'a le libellé PROTOTYPE. |
| `README.md`, « The provider API has no screen yet » | pas d'écran pour la console fournisseur | `frontend/src/platform/PlatformConsole.tsx` existe (organisations, paiements à revoir, e-mails en échec). |
| `README.md`, tableau API | `/api/public/tickets/{id}`, `/{id}/cancel` | le chemin prend le **jeton de suivi**, pas l'id : `/api/public/tickets/{token}` (`PublicController`). |
| `README.md`, tableau API | liste partielle | il manque notamment `PUT /api/platform/staff/{id}/role`, `/api/platform/support-access`, `/api/platform/audit`, `/api/platform/admin/payments-to-review`, `/api/platform/admin/emails/failed`, `/api/tickets/{id}/transfer`, `/api/tickets/export`, `/api/stats`, `/api/export/full`, et toute la réservation publique `/api/public/booking/**`, `/api/public/appointments/**`. |
| `README.md`, « Accounting » | rien n'est construit ; il faudrait publier des événements | les événements `InvoiceIssued` et `PaymentRecorded` sont publiés par l'outbox (seul le connecteur Odoo n'existe pas, voir `docs/ODOO_HOOK.md`). |
| `docs/ci-cd.md` | la matrice backend teste `profile-notification-service` et `staff-admin` ; `staff-admin` « tourne dans docker compose » | `.github/workflows/ci.yml` teste `api-gateway`, `queue-service`, `appointment-service`, `platform-service`, `tiko-context` ; ni `staff-admin` ni `profile-notification-service` ne sont dans `docker-compose.yml`. |
| `docs/legacy-and-hygiene.md` | seuls `eureka-server` et `config-service` sont hérités ; la CI GitHub teste `profile-notification-service` et `staff-admin` | `profile-notification-service` et `staff-admin` ne sont pas non plus dans `docker-compose.yml` ni dans `k8s/` ; la CI GitHub ne les teste plus. |
| `docs/known-gaps.md` | `PUT /api/establishments/{id}/status` ; `POST /api/appointments` ne consulte rien | cet endpoint n'existe plus ; la création d'un rendez-vous demande le vrai statut de l'organisation à `platform-service` (`/internal/organizations/{id}/standing`). |
| `docs/DECISIONS.md` (non versionné) | « Phase 0 skeleton. Nothing below is implemented », choix d'identité en attente | le choix est appliqué : un realm Keycloak `tiko` + les adhésions dans la base de la plateforme (`membership`). |

## Fichiers de CI/CD et de déploiement en retard (non modifiés)

| Fichier | Constat |
|---|---|
| `.gitlab-ci.yml` | **dépassé, confirmé** : il teste et construit `profile-notification-service` et `staff-admin` (absents de la pile), ne teste pas `platform-service`, n'installe ni `tiko-context` ni `tiko-messaging` (les services en dépendent), et construit avec le contexte `backend/$SERVICE` alors que les Dockerfiles attendent le contexte `backend` (ils copient `tiko-context/` et `tiko-messaging/`). |
| `.github/workflows/ci.yml` | installe `tiko-context` mais **pas `tiko-messaging`**, dont dépendent `platform-service`, `queue-service` et `appointment-service` ; `tiko-messaging` n'est pas dans la matrice de tests. |
| `k8s/` | aucun manifeste pour `platform-service` ni pour RabbitMQ ; la pile Kubernetes ne correspond pas à `docker-compose.yml`. |

## A vérifier

- **Accès support et données des clients finaux.** Avec un accès support actif, `TenantContext.requireRole(...)` laisse passer `SUPPORT` pour toute lecture. D'après le code, le support peut donc lire les noms des clients sur le guichet et les exports complets réservés à `ORG_ADMIN` (`/api/export/full`, `/api/appointments/export/full`). Cela contredit l'idée que « le fournisseur ne voit jamais les données des clients finaux ». Non testé. Voir [03](03-roles-et-visibilite.md).
- **Inscription jamais payée.** Aucune transition ne sort de `PENDING_PAYMENT` à part le paiement ; aucun nettoyage d'une inscription abandonnée n'a été trouvé. Voir [05](05-cycle-de-vie-organisation.md).
- **Policies de la base `platform`.** Les policies de row-level security par table de `platform` n'ont pas été redessinées une à une. Voir [04](04-isolation-multi-tenant.md).
- **`docs/gap-analysis.md`, `docs/analysis-landing-and-onboarding.md`, `docs/manual-test-checklist.md`, `GAP_REPORT.md`** (non versionnés) n'ont pas été comparés ligne à ligne au code.
- **Modules hérités** (`eureka-server`, `config-service`, `profile-notification-service`, `staff-admin`) : absents des diagrammes parce qu'ils ne sont pas déployés ; leur avenir est une décision d'équipe (`docs/legacy-and-hygiene.md`).
