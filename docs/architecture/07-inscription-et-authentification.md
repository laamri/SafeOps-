# 07 · Inscription et authentification

**Ce qu'on a déjà vu** : les plans, les limites et les modules ([06-plans-et-modules](06-plans-et-modules.md)).

**Ce qu'on ajoute ici** : comment une organisation naît (inscription), et comment un membre se connecte. Point clé : **Keycloak dit seulement qui est l'utilisateur** ; l'organisation, le rôle et les sites sont dans la base de la plateforme (`membership`).

## Diagramme 1 : l'inscription

```mermaid
sequenceDiagram
    actor U as Futur ORG_ADMIN
    participant GW as api-gateway
    participant PS as platform-service
    participant KC as Keycloak
    participant DB as PostgreSQL (platform)
    participant MQ as RabbitMQ

    U->>GW: POST /api/platform/signup (chemin public, sans jeton)
    GW->>PS: transmis
    PS->>KC: crée le compte (admin API, client tiko-platform)
    KC-->>PS: subject
    PS->>DB: une transaction : organization PENDING_PAYMENT, membership ORG_ADMIN, email_verification (hash), signup_session (hash), subscription, première facture, event_outbox
    Note over PS,KC: si la transaction échoue, le compte Keycloak est supprimé
    PS-->>U: 201 signupId + signupToken (le jeton n'est stocké que haché)
    PS-)MQ: EmailQueued : e-mail signup.verify avec le lien
    U->>GW: POST /api/platform/signup/verify (jeton de l'e-mail, usage unique)
    GW->>PS: transmis
    PS->>DB: email_verification.used_at, membership.email_verified = true
    PS->>KC: marque l'e-mail vérifié
    U->>GW: POST /api/platform/signup/{signupId}/checkout + X-Signup-Token
    Note over U,PS: paiement : voir le fichier 10. L'organisation devient ACTIVE seulement par le webhook signé.
```

## Diagramme 2 : la connexion et une requête authentifiée

```mermaid
sequenceDiagram
    actor M as Membre
    participant FE as frontend
    participant KC as Keycloak
    participant GW as api-gateway
    participant PS as platform-service

    M->>FE: Se connecter
    FE->>KC: Authorization Code + PKCE S256 (client public frontend)
    KC-->>M: page de connexion Keycloak (le mot de passe ne passe jamais par Tiko)
    KC-->>FE: access token JWT (audience tiko-api)
    FE->>GW: GET /api/platform/me + Authorization Bearer
    GW->>KC: clés publiques JWKS (en cache 10 min)
    GW->>GW: signature RS256, expiration, audience
    GW->>PS: GET /internal/context?subject=... (signé en SERVICE)
    PS-->>GW: organisation, statut, rôle, sites, modules lus dans membership et plan
    GW->>PS: GET /api/platform/me + contexte signé
    PS-->>FE: 200
```

## Comment le lire

- Le realm Keycloak `tiko` n'a **ni rôle, ni groupe**, et l'auto-inscription y est fermée (`keycloak/bootstrap.sh`) : seul `platform-service` crée les comptes (inscription, invitations).
- Les jetons de l'inscription (lien de vérification, `X-Signup-Token`) sont aléatoires ; la base ne garde que leur hash (`email_verification.token_hash`, `signup_session.token_hash`).
- Un utilisateur peut appartenir à plusieurs organisations : le navigateur choisit avec l'en-tête `X-Tiko-Organization`, sinon la première est prise. Choisir une organisation dont on n'est pas membre ne donne rien.
- Le contexte est relu en base **à chaque requête** : retirer un membre ou suspendre une organisation prend effet tout de suite, sans attendre l'expiration du jeton.

## Pour la soutenance

« Keycloak authentifie, la plateforme autorise. Le jeton prouve qui est l'utilisateur ; à chaque requête, la passerelle demande à la plateforme ce qu'il a le droit de faire et dans quelle organisation, puis signe cette réponse pour les services. »
