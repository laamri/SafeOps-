# 09 · Parcours client : le rendez-vous

**Ce qu'on a déjà vu** : le client sans compte qui prend un ticket et le suit avec un jeton ([08-parcours-client-file-attente](08-parcours-client-file-attente.md)).

**Ce qu'on ajoute ici** : le même client réserve un **rendez-vous** sur une file, reçoit une confirmation par e-mail avec un lien de gestion, puis peut annuler ou déplacer.

## Diagramme 1 : réserver

```mermaid
sequenceDiagram
    actor C as Client final
    participant GW as api-gateway
    participant AS as appointment-service
    participant QS as queue-service
    participant PS as platform-service
    participant MQ as RabbitMQ

    C->>GW: GET /api/public/booking/{code}/slots
    GW->>AS: chemin public
    AS->>QS: GET /internal/public-queues/{code} (signé en SERVICE)
    QS-->>AS: organisation, site, rythme, horaires de la semaine
    AS-->>C: créneaux libres (30 jours au plus, jamais dans les 30 prochaines minutes)
    C->>GW: POST /api/public/booking/{code} (créneau, nom, e-mail)
    GW->>AS: transmis
    AS->>AS: rate limit : 5 réservations par IP en 10 min
    AS->>PS: GET /internal/organizations/{id}/standing
    alt l'organisation ne peut pas travailler
        AS-->>C: UNAVAILABLE (réponse neutre)
    else peut travailler
        AS->>AS: au plus 3 rendez-vous actifs par e-mail dans l'organisation
        AS->>AS: un seul rendez-vous par file et par créneau (réservations sérialisées)
        AS->>AS: INSERT appointment BOOKED, manage_hash = SHA-256(jeton), outbox EmailRequested
        AS-->>C: 201 + jeton de gestion (donné une seule fois)
        AS-)MQ: EmailRequested appointment.confirmed (destinataire + valeurs du modèle)
        MQ-)PS: platform.email-requests : rend l'e-mail en français et l'envoie
    end
```

## Diagramme 2 : la vie d'un rendez-vous

```mermaid
stateDiagram-v2
    [*] --> BOOKED : réservé (client) ou créé (équipe)
    BOOKED --> BOOKED : déplacé par le client (move), e-mail appointment.moved
    BOOKED --> CANCELLED : annulé par le client (cancel)
    BOOKED --> COMPLETED : l'équipe le termine (complete)
    BOOKED --> NO_SHOW : l'équipe le marque absent (no-show)
    CANCELLED --> [*]
    COMPLETED --> [*]
    NO_SHOW --> [*]
```

## Comment le lire

- Comme pour les tickets, le client n'envoie jamais d'organisation ni de site : `appointment-service` les demande à `queue-service` à partir du code public.
- Le **vrai** statut de l'organisation est demandé à chaque réservation, annulation et déplacement (fail closed, réponse neutre `UNAVAILABLE`).
- Limite par e-mail : `tiko.public.appointments-per-email=3` rendez-vous actifs (`409 APPOINTMENT_LIMIT`). Un créneau pris renvoie `409 SLOT_TAKEN`.
- Le lien de gestion (`/api/public/appointments/{token}`, `/slots`, `/cancel`, `/move`) ne marche qu'avec le jeton ; la base ne garde que `manage_hash`.
- Les rendez-vous existent sur **tous** les plans. Seuls les e-mails de rappel (`ReminderJob`, toutes les heures, rendez-vous dans les 24 h) demandent le module `REMINDERS`.
- L'e-mail ne contient que ce dont il a besoin : le destinataire et les valeurs du modèle voyagent dans le message `EmailRequested` (fichier [11](11-messagerie-asynchrone.md)).

## Pour la soutenance

« La réservation suit les mêmes règles que le ticket : pas de compte, un jeton dont seule l'empreinte est stockée, et le vrai statut de l'organisation vérifié à chaque action. La confirmation part de façon asynchrone, donc une panne d'e-mail ne bloque jamais la réservation. »
