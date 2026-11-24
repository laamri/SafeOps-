# 14 · Sécurité en couches

**Ce qu'on a déjà vu** : les tables de chaque service ([13-modele-de-donnees](13-modele-de-donnees.md)).

**Ce qu'on ajoute ici** : rien de nouveau dans le système, mais **toutes les protections sur une seule image**, chacune reliée au fichier qui l'explique. Une attaque doit traverser toutes les couches ; chacune suffit souvent à elle seule.

## Diagramme 1 : la requête d'un membre, de l'extérieur vers la donnée

```mermaid
flowchart TB
    R([Requête d'un membre]):::acteur
    L1[1. Réseau : 3 ports publiés en 127.0.0.1<br/>services et bases sur le réseau interne]:::service
    L2[2. JWT RS256 vérifié par api-gateway<br/>clés JWKS de Keycloak, audience tiko-api]:::service
    L3[3. En-têtes X-Auth-* du client supprimés<br/>contexte lu en base, signé HMAC-SHA256, 30 s]:::service
    L4[[4. TenantContextFilter : signature,<br/>SUPPORT en lecture seule, statut, read_only]]:::lib
    L5[[5. ModuleInterceptor : 403 MODULE_LOCKED]]:::lib
    L6[6. requireRole : 403 FORBIDDEN]:::service
    L7[(7. Row-level security PostgreSQL<br/>organization_id + site_id, FORCE)]:::donnees
    L8[(8. Trigger : statut, plan et échéance<br/>modifiables par la plateforme seule)]:::donnees
    A[(audit_log<br/>actions, refus, accès support)]:::donnees

    R --> L1 --> L2 --> L3 --> L4 --> L5 --> L6 --> L7
    L7 --- L8
    L6 -.->|trace| A

    classDef acteur fill:#fef3c7,stroke:#b45309,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef lib fill:#f3e8ff,stroke:#7e22ce,color:#111
    classDef donnees fill:#f3f4f6,stroke:#374151,color:#111
```

## Diagramme 2 : les autres portes d'entrée

```mermaid
flowchart LR
    C([Client final]):::acteur
    PP[Stripe ou Fake]:::externe
    SV[Service qui publie]:::service
    T[Jetons aléatoires 256 bits<br/>seul le SHA-256 est stocké<br/>policy public_lookup]:::service
    RL[Rate limits par IP et par file<br/>2 tickets par appareil<br/>3 rendez-vous par e-mail]:::service
    N[Vrai statut demandé à chaque action<br/>réponse neutre UNAVAILABLE]:::service
    W[Signature sur le corps brut<br/>event_id unique, IGNORED_STALE]:::service
    O[(event_outbox sous RLS<br/>ajout libre, lecture par le relais seul)]:::donnees

    C --> T --> RL --> N
    PP --> W
    SV --> O

    classDef acteur fill:#fef3c7,stroke:#b45309,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef donnees fill:#f3f4f6,stroke:#374151,color:#111
    classDef externe fill:#ffffff,stroke:#6b7280,stroke-dasharray:5 5,color:#111
```

## Comment le lire

| Couche | Ce qu'elle bloque | Expliqué dans |
|---|---|---|
| Réseau (ports en loopback, réseau `backend`) | appeler un service ou une base sans passer par la passerelle | [02](02-services.md) |
| JWT vérifié par `api-gateway` | un utilisateur non connecté, un jeton expiré ou d'une autre audience | [07](07-inscription-et-authentification.md) |
| Contexte signé (`ContextSigner`) | des en-têtes `X-Auth-*` forgés, rejoués ou réutilisés sur un autre chemin | [04](04-isolation-multi-tenant.md) |
| `TenantContextFilter` | les écritures d'une organisation suspendue, d'une adhésion en lecture seule, ou du support | [04](04-isolation-multi-tenant.md), [05](05-cycle-de-vie-organisation.md) |
| Rôles (`requireRole`, `requirePlatformRole`) | un agent qui gère l'équipe, un membre qui ouvre la console fournisseur | [03](03-roles-et-visibilite.md) |
| Modules (`@Module`, `ModuleInterceptor`) | une fonction hors du plan | [06](06-plans-et-modules.md) |
| Row-level security | lire ou écrire la ligne d'une autre organisation ou d'un autre site | [04](04-isolation-multi-tenant.md) |
| Trigger `organization_billing_guard` | changer son propre statut ou son plan | [05](05-cycle-de-vie-organisation.md) |
| Jetons hachés, `public_lookup` | deviner ou lire le ticket ou le rendez-vous d'un autre client | [08](08-parcours-client-file-attente.md), [09](09-parcours-rendez-vous.md) |
| Rate limits (en mémoire) et limites en base | inonder une file de faux tickets | [08](08-parcours-client-file-attente.md), [09](09-parcours-rendez-vous.md) |
| Signature du webhook, `event_id` unique | activer une organisation sans payer, appliquer un paiement deux fois | [10](10-facturation-et-paiement.md) |
| RLS de `event_outbox`, `processed_event` | lire les événements des autres, traiter un message deux fois | [11](11-messagerie-asynchrone.md) |
| Rôle `PURGE` limité à une organisation | qu'une purge touche une autre organisation | [12](12-purge-et-donnees.md) |
| Tests de découverte des endpoints et des modules | un nouvel endpoint sans cas d'attaque ou sans module | [04](04-isolation-multi-tenant.md), [06](06-plans-et-modules.md) |

## Pour la soutenance

« La sécurité est en profondeur : même si une couche avait un bug, la suivante bloquerait encore. La plus importante est la dernière, la row-level security : c'est la base de données elle-même qui refuse de rendre la ligne d'une autre organisation. »
