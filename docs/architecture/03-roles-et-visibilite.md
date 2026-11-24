# 03 · Rôles et visibilité : qui voit quoi

**Ce qu'on a déjà vu** : les pièces déployées et qui appelle qui ([02-services](02-services.md)).

**Ce qu'on ajoute ici** : les rôles de chaque niveau, ce que chacun peut voir, et l'accès support que seul un `ORG_ADMIN` peut ouvrir.

## Diagramme 1 : les rôles par niveau

```mermaid
flowchart TB
    subgraph Fournisseur["Fournisseur : table platform_staff, aucune organisation"]
        SA([SUPER_ADMIN]):::acteur
        SU([SUPPORT]):::acteur
    end
    subgraph Organisation["Organisation : table membership, un rôle par organisation"]
        OA([ORG_ADMIN<br/>tous les sites]):::acteur
        MA([MANAGER<br/>ses sites]):::acteur
        AG([AGENT<br/>ses sites]):::acteur
    end
    CL([Client final<br/>aucun compte, un jeton par ticket ou rendez-vous]):::acteur

    CONSOLE["/api/platform/admin/**<br/>statut, plan, compteurs"]:::service
    ORGDATA[Données de l'organisation<br/>sites, équipe, files, tickets, rendez-vous]:::service
    PUBLIC["/api/public/**<br/>sa file, son ticket, son rendez-vous"]:::service

    SA -->|lit et agit : suspend, lift, extend-grace| CONSOLE
    SU -->|lit| CONSOLE
    OA & MA & AG --> ORGDATA
    CL --> PUBLIC
    SA & SU -.->|seulement avec un accès support actif : rôle SUPPORT, lecture seule| ORGDATA

    classDef acteur fill:#fef3c7,stroke:#b45309,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
```

## Diagramme 2 : l'accès support (24 h, audité)

```mermaid
sequenceDiagram
    actor OA as ORG_ADMIN
    actor SU as Fournisseur (SUPER_ADMIN ou SUPPORT)
    participant GW as api-gateway
    participant PS as platform-service
    participant DB as PostgreSQL (platform)

    OA->>GW: POST /api/platform/support-access (hours = 24, de 1 à 72)
    GW->>PS: requête signée
    PS->>DB: INSERT support_grant (expires_at = maintenant + 24 h)
    SU->>GW: GET une page de l'organisation + en-tête X-Tiko-Organization
    GW->>PS: GET /internal/context
    PS->>DB: support_grant actif ?
    PS->>DB: INSERT audit_log SUPPORT_ACCESS_USED (méthode + chemin)
    PS-->>GW: rôle SUPPORT, tous les sites, readOnly
    GW-->>SU: la page, en lecture seule
    SU->>GW: une écriture (POST, PUT, DELETE)
    GW-->>SU: 403 FORBIDDEN, renvoyé par le service (TenantContextFilter refuse toute écriture de SUPPORT)
    OA->>GW: POST /api/platform/support-access/id/revoke
```

## Comment le lire

- Le fournisseur (`SUPER_ADMIN`, `SUPPORT`) n'appartient à **aucune organisation** : son contexte n'a pas d'`organizationId`, donc la row-level security ne lui montre aucune ligne d'organisation. Sa console (`/api/platform/admin/organizations`) donne statut, plan et compteurs, jamais un nom ni un e-mail.
- Un `MANAGER` n'est manager que si le plan a le module `MANAGER_ROLE` ; sinon la passerelle reçoit le rôle `AGENT` (`InternalContextController`, étape 4).
- `MANAGER` et `AGENT` ne voient que les sites qui leur sont affectés (`membership_site`) ; `ORG_ADMIN` est affecté à tous les sites.
- L'accès support est donné par un `ORG_ADMIN`, 24 h par défaut (72 h au plus), révocable. Pendant ce temps, tout membre du fournisseur (`SUPER_ADMIN` comme `SUPPORT`) qui choisit l'organisation (en-tête `X-Tiko-Organization`) reçoit le rôle `SUPPORT`. Chaque requête du support est écrite dans le journal d'audit **de l'organisation**, qu'elle peut lire.
- Les clients finaux n'ont aucun compte : un jeton aléatoire (dont seul le hash est stocké) leur donne accès à leur ticket ou leur rendez-vous, et à rien d'autre (fichier [08](08-parcours-client-file-attente.md)).

## Pour la soutenance

« Le fournisseur ne voit aucune donnée d'une organisation, sauf si son administrateur ouvre un accès support limité dans le temps ; même alors, c'est en lecture seule et chaque consultation apparaît dans le journal d'audit de l'organisation. »

## A vérifier

- Avec un accès support actif, `requireRole(...)` laisse passer `SUPPORT` pour toutes les **lectures** (`TenantContext.requireRole`). D'après le code, le support peut donc lire ce que lit l'équipe, y compris les noms des clients sur le guichet (`/api/queues/{id}/counter`) et les exports complets réservés à `ORG_ADMIN` (`/api/export/full`, `/api/appointments/export/full`, sans module, donc sur tous les plans), qui contiennent noms et e-mails des clients. Aucun test ne vérifie ce cas. À confirmer : est-ce voulu ?
