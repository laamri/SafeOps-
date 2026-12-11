# Known gaps

État vérifié le 2026-12-07 avec `scripts/e2e/scenario.py` (130 vérifications) et dans le navigateur.

## Fonctionnel

- **Fermetures exceptionnelles** : aucune notion de fermeture datée (jour férié, fermeture ponctuelle) n’existe dans Organization, Queue ou Appointment. Seuls l’horaire hebdomadaire du site, les plages par guichet/prestation et la maintenance d’un guichet sont gérés.
- **Horaires affichés** : la page publique affiche les horaires généraux de l’espace (`workspace_opens_at/closes_at`, 09:00–17:00 par défaut), pas l’horaire hebdomadaire réellement utilisé pour les créneaux.
- **Statut du rendez-vous** : après check-in et service, le rendez-vous reste « Confirmé » côté citoyen ; seul le ticket porte l’avancement.

- **Production des adresses** : en production, `*.<domaine>` doit pointer vers le proxy avec un certificat wildcard, et le proxy doit préserver le Host. Rien de cela n’est configuré ici (aucun changement d’infrastructure réelle).
- **Thème Keycloak** : la page de connexion est neutre (« Connexion ») mais garde le thème Keycloak par défaut. Elle ne reprend pas le logo ni la couleur de l’organisation.

## E-mails

- En local, le serveur SMTP est Mailpit (service `mailpit`) : il accepte et garde tous les messages, sans jamais les relayer ; consultation sur http://localhost:8025. Keycloak (vérification d’e-mail, mot de passe oublié) et Organization (`email_outbox` puis `SmtpOutboxDispatch`) y envoient. Sans `TIKO_SMTP_HOST` et `TIKO_MAIL_FROM`, retour au mode simulé : les e-mails restent dans `email_outbox` et Keycloak n’envoie rien.
- Les avis au citoyen (file, rendez-vous) portent le nom de l’organisation comme nom d’expéditeur (colonne `email_outbox.sender_name`, migration Organization V25) et ne mentionnent pas Tiko. L’adresse d’expédition reste `TIKO_MAIL_FROM`, commune à toutes les organisations. Les e-mails de Keycloak sont en anglais (realm sans internationalisation).
- Keycloak 26.7 inscrit le citoyen sans mot de passe : il le choisit après avoir confirmé son e-mail.
- Lien de vérification ouvert dans le même navigateur (autre onglet compris) : retour à l’espace citoyen de l’organisation où l’inscription a commencé. Ouvert dans un autre navigateur : Keycloak ne connaît plus cette adresse et propose « Back to application », qui mène au portail (`rootUrl` du client `frontend`) ; le citoyen doit alors rouvrir l’adresse de son organisation.
- Relancer `keycloak-init` remet les adresses du client `frontend` à la liste de base ; Organization les rétablit au passage suivant de sa synchronisation (10 s), qui vérifie désormais le client à chaque passage.
- Production : fournisseur SMTP réel à configurer dans `TIKO_SMTP_*`, avec SPF, DKIM et DMARC ; non fait.

## Données

- **Profils métier vers User Service** : User Service n’expose que `/api/citizen/me`. Les appartenances (personnel : `membership`, citoyens : `citizen_membership`) restent dans la base plateforme d’Organization, seule source de vérité.
- **Base par tenant** : `onboarding-service provision-database <uuid>` crée la base et les schémas, mais aucun service ne route encore vers elle ; le trafic utilise les bases partagées protégées par RLS. Copie des données, bascule et retour arrière restent à écrire.

## Tests de régression

- Unitaires : `HandlesTest` (organization-service), domaine Queue (`CallExpiryJobTest`, `AppointmentArrivalOwnerTest`).
- API (Testcontainers, `mvn clean test` par service) : `OrganizationAddressTest`, `PlatformEndpointIsolationTest`, `RowSecurityTest`, `EndpointIsolationTest` et `RowSecurityAndFreshStartTest` (Queue), `AppointmentIsolationTest` et `AppointmentStandingTest`, `GatewayContextFilterTest` et `GatewayRoutesTest`. Les inventaires d'isolation couvrent de nouveau tous les endpoints ; les tables outbox de Queue et d'Appointment sont sous RLS forcée (migrations Queue V27, Appointment V16).
- Bout en bout : `scripts/e2e/scenario.py` (pile Docker en marche, Mailpit compris) : e-mails lus dans Mailpit, inscription citoyenne par Keycloak avec le lien de vérification reçu.
- Navigateur (Playwright, contre la pile en marche, `BASE_URL` = adresse d’une organisation) : `citizen-booking.spec.ts` (connexion, « Prendre un rendez-vous » depuis Mes rendez-vous, premier jour avec un créneau, réservation), `arrival-scan.spec.ts` (QR code d’entrée lu par la caméra, simulée par un flux vidéo ; code refusé ; lien collé sans caméra) et `admin-services-repair.spec.ts` (`BASE_URL` = portail ; une prestation restée sans file est ouverte dès que l’administrateur ouvre Prestations) et `organization-address.spec.ts` (`BASE_URL` = portail ; une adresse qui ne sert aucune organisation, inconnue ou suspendue, affiche « Espace indisponible » et non la page d’accueil Tiko) et `invitation-switch-account.spec.ts` (`BASE_URL` = portail ; invitation ouverte avec le compte de l’administrateur : message, « Changer de compte » déconnecte puis ouvre la connexion, retour sur l’invitation acceptée). L’image `mcr.microsoft.com/playwright` ne s’installe pas sur ce poste (erreur containerd) : lancés dans `node:22-bookworm` avec `npx playwright install --with-deps chromium` et `PW_HOST_RULES`. `mobile.spec.ts` et vérifications manuelles de `acces-tiko.md`.
- Unitaires frontend (vitest) : `customer/arrival-link.test.ts` (lecture du lien du QR code d’entrée).

## Historique (non revérifié le 2026-12-06)

- Appointments can still be booked on a suspended establishment until service-to-service checks cover booking (`AppointmentServiceTest.rejectsAppointmentOnASuspendedEstablishmentUntilSlice3`).
