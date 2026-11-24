# 06 · Plans et modules : ce que chaque offre permet

**Ce qu'on a déjà vu** : le statut de l'organisation, qui décide si elle peut écrire ([05-cycle-de-vie-organisation](05-cycle-de-vie-organisation.md)).

**Ce qu'on ajoute ici** : le **plan** de l'organisation (table `plan`), qui fixe des limites (sites, équipe) et des modules optionnels. Un plan ne fait que **réduire** des droits, jamais en ajouter.

## Diagramme 1 : les trois plans

```mermaid
flowchart LR
    E[ESSENTIEL<br/>1 site, 3 membres<br/>aucun module]:::service
    P[PRO<br/>3 sites, 10 membres<br/>MANAGER_ROLE, TICKET_TRANSFER, BRANDING,<br/>EXPORT, REMINDERS, FULL_STATS]:::service
    M[MULTI_SITES<br/>sites et membres illimités<br/>les modules de PRO + AUDIT]:::service

    E -->|rank 1 vers 2| P -->|rank 2 vers 3| M

    classDef service fill:#dcfce7,stroke:#15803d,color:#111
```

## Diagramme 2 : comment une limite ou un module est vérifié

```mermaid
flowchart TB
    R([Requête d'un membre]):::acteur
    GW[api-gateway<br/>ajoute X-Auth-Modules signé,<br/>lu dans la table plan à chaque requête]:::service
    MI[[ModuleInterceptor<br/>lit @Module sur l'endpoint]]:::lib
    L[403 MODULE_LOCKED]:::interdit
    H[Endpoint]:::service
    C{Limite du plan ?<br/>sites ou membres}:::service
    PL[409 PLAN_LIMIT]:::interdit
    OK[Création acceptée]:::service

    R --> GW --> MI
    MI -->|module absent du plan| L
    MI -->|module présent, ou @Module NONE| H
    H --> C
    C -->|limite atteinte| PL
    C -->|sous la limite| OK

    classDef acteur fill:#fef3c7,stroke:#b45309,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef lib fill:#f3e8ff,stroke:#7e22ce,color:#111
    classDef interdit fill:#fee2e2,stroke:#b91c1c,color:#111
```

## Comment le lire

- Valeurs réelles de la table `plan` : `ESSENTIEL` (1 site, 3 membres, aucun module), `PRO` (3 sites, 10 membres), `MULTI_SITES` (`max_sites` et `max_staff` à `NULL` = illimité, seul plan avec `AUDIT`). Les prix sont `NULL` (pas encore décidés) ; `PLATFORM_PROVISIONAL_PRICES` en donne pour les tests.
- Chaque endpoint déclare son module avec `@Module(...)` ou `@Module(Module.NONE)`. Exemples : `POST /api/tickets/{id}/transfer` (`TICKET_TRANSFER`), `GET /api/tickets/export` et `GET /api/appointments/export` (`EXPORT`), `GET /api/stats/full` (`FULL_STATS`), `GET /api/platform/audit` (`AUDIT`). `ModuleDeclarationTest` fait échouer le build si un endpoint n'en déclare aucun.
- Certains modules sont vérifiés dans le code plutôt que sur l'endpoint : `MANAGER_ROLE` (sans lui, un `MANAGER` agit comme `AGENT`), `BRANDING` (couleurs d'un site), `REMINDERS` (e-mails de rappel des rendez-vous).
- **Comptage de l'équipe** : sont comptés les membres `active`, non `read_only`, **hors `ORG_ADMIN`** (`STAFF_COUNTED`). Les sites comptés sont ceux qui ne sont pas `read_only`. Inviter un `ORG_ADMIN` n'est donc jamais bloqué par la limite.
- Après un passage à un plan inférieur, l'`ORG_ADMIN` choisit les sites et membres gardés (`/api/platform/billing/downgrade-choice`) ; les autres passent en `read_only` (lecture seule).
- Jamais verrouillés par un plan : l'isolation, l'enregistrement de l'audit, la facturation, la page publique, le suivi d'un ticket et l'export complet (`/api/export/full`, `@Module(Module.NONE)`).

## Pour la soutenance

« Les plans ne sont pas codés en dur : ils viennent d'une table. La passerelle met les modules du plan dans le contexte signé, et chaque endpoint déclare le module dont il a besoin ; un test vérifie qu'aucun endpoint n'a oublié de le déclarer. »
