# 08 · Parcours client : la file d'attente

**Ce qu'on a déjà vu** : comment un membre de l'organisation s'inscrit et se connecte ([07-inscription-et-authentification](07-inscription-et-authentification.md)).

**Ce qu'on ajoute ici** : le client final, **sans compte** : il scanne un QR code, prend un ticket, puis suit sa place. Tout repose sur deux secrets aléatoires : le code du QR code et le jeton de suivi.

## Diagramme 1 : prendre un ticket et le suivre

```mermaid
sequenceDiagram
    actor C as Client final
    participant GW as api-gateway
    participant QS as queue-service
    participant PS as platform-service
    participant DB as PostgreSQL (tiko)

    C->>GW: GET /api/public/queues/{code} (code du QR code)
    GW->>QS: chemin public, aucun jeton
    QS->>QS: rate limit : 120 lectures par minute et par IP
    QS->>DB: tiko.lookup = code (policy public_lookup)
    QS-->>C: nom de la file, OPEN ou CLOSED, attente estimée
    C->>GW: POST /api/public/queues/{code}/tickets (nom et e-mail facultatifs) + X-Tiko-Device
    GW->>QS: transmis
    QS->>QS: rate limits : 10 tickets par IP en 10 min, 60 par file et par minute
    QS->>PS: GET /internal/organizations/{id}/standing (le VRAI statut, maintenant)
    alt organisation SUSPENDED, CANCELLED, non payée, ou site en lecture seule
        QS-->>C: 503 UNAVAILABLE (même réponse neutre, quelle que soit la raison)
    else peut travailler
        QS->>DB: numéro suivant (ligne de la file verrouillée), au plus 2 tickets actifs par appareil
        QS->>DB: INSERT ticket avec tracking_hash = SHA-256(jeton), device_hash
        QS-->>C: 201 + jeton de suivi (donné une seule fois)
    end
    loop toutes les 5 secondes (CustomerPages.tsx)
        C->>GW: GET /api/public/tickets/{jeton}
        GW->>QS: transmis
        QS->>DB: tiko.lookup = SHA-256(jeton)
        QS-->>C: statut, position, attente estimée, guichet
    end
```

## Diagramme 2 : le ticket, de sa création à sa fin

```mermaid
stateDiagram-v2
    [*] --> WAITING : ticket pris
    WAITING --> CALLED : un agent appelle (call-next)
    WAITING --> CANCELLED : le client annule
    CALLED --> SERVED : servi
    CALLED --> NO_SHOW : absent
    CALLED --> WAITING : transféré vers une autre file (TICKET_TRANSFER)
    WAITING --> WAITING : transféré vers une autre file
    SERVED --> [*]
    NO_SHOW --> [*]
    CANCELLED --> [*]
```

## Comment le lire

- Ni le code du QR code ni le jeton ne contiennent l'organisation ou le site : `queue-service` les retrouve. Sans contexte signé, la row-level security ne montre **que** la ligne dont le secret est cherché (policy `public_lookup` sur `tiko.lookup`).
- Le jeton fait 32 octets aléatoires (`PublicTokens`, 43 caractères) ; la base ne garde que son SHA-256 (`ticket.tracking_hash`). Un jeton mal formé n'est même pas cherché.
- Avant **chaque** création, `queue-service` demande le vrai statut à la plateforme. Si la plateforme ne répond pas, rien n'est créé (fail closed). Le client reçoit toujours `UNAVAILABLE`, sans raison : il n'apprend pas qu'une organisation a un impayé.
- Quand l'organisation ne peut plus travailler, les tickets existants restent visibles mais en lecture seule (pas d'annulation).
- Les limites (`tiko.public.*`) sont des valeurs provisoires, comptées **en mémoire** par instance de service ; la limite de 2 tickets actifs par appareil est comptée en base.
- Si le client a donné un e-mail, il est prévenu quand son tour approche (`queue.soon_next`, `queue.soon_ahead`, par RabbitMQ, fichier [11](11-messagerie-asynchrone.md)).
- Le diagramme 2 reprend `Ticket.java` : chaque méthode exige un statut de départ précis, sinon `TicketTransitionException` (`409 INVALID_TRANSITION`).

## Pour la soutenance

« Le client n'a pas de compte : il ne détient qu'un jeton aléatoire, dont la base ne connaît que l'empreinte. Avant chaque ticket on vérifie le vrai statut de l'organisation, et en cas de problème le client reçoit un message neutre, sans détail sur l'organisation. »

