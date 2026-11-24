# 04 · Isolation multi-tenant : une organisation ne voit jamais une autre

**Ce qu'on a déjà vu** : les rôles et ce que chacun a le droit de voir ([03-roles-et-visibilite](03-roles-et-visibilite.md)).

**Ce qu'on ajoute ici** : **comment** c'est garanti : un contexte signé par la passerelle, un garde central dans chaque service, et la row-level security de PostgreSQL qui filtre chaque requête par `organization_id` et `site_id`.

## Diagramme 1 : les trois verrous

```mermaid
flowchart LR
    U([Membre d'une organisation]):::acteur
    GW[api-gateway<br/>1. vérifie le JWT<br/>2. supprime tout en-tête X-Auth-*<br/>3. signe le contexte]:::service
    PS[platform-service<br/>/internal/context]:::service
    TC[[TenantContextFilter<br/>garde central, tiko-context]]:::lib
    H[Code métier<br/>sans aucun filtre d'organisation]:::service
    PG[(PostgreSQL<br/>FORCE ROW LEVEL SECURITY<br/>policy tenant_isolation)]:::donnees
    X[401 UNAUTHENTICATED<br/>403 FORBIDDEN, ORG_SUSPENDED, READ_ONLY]:::interdit

    U -->|Bearer JWT| GW
    GW -->|qui est ce sujet ?| PS
    PS -->|organisation, statut, rôle, sites, modules| GW
    GW -->|X-Auth-* + X-Auth-Signature HMAC-SHA256| TC
    TC -->|signature fausse, écriture interdite| X
    TC -->|contexte accepté| H
    H -->|SELECT sans WHERE organization_id| PG
    TC -.->|"set_config tiko.org_id, tiko.site_ids, tiko.role"| PG

    classDef acteur fill:#fef3c7,stroke:#b45309,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef lib fill:#f3e8ff,stroke:#7e22ce,color:#111
    classDef donnees fill:#f3f4f6,stroke:#374151,color:#111
    classDef interdit fill:#fee2e2,stroke:#b91c1c,color:#111
```

La flèche en pointillés n'est pas un message RabbitMQ : elle montre que le contexte est **posé sur la connexion** (`TenantDataSource`), pas transmis par le code métier.

## Diagramme 2 : une requête mise dans son périmètre

```mermaid
sequenceDiagram
    actor A as AGENT (site s1, organisation A)
    participant GW as api-gateway
    participant PS as platform-service
    participant QS as queue-service
    participant DB as PostgreSQL (base tiko)

    A->>GW: GET /api/queues?siteId=s1 + Bearer JWT
    GW->>GW: JWT valide ? (RS256, audience tiko-api, clés JWKS de Keycloak)
    GW->>GW: supprime tout en-tête X-Auth-* envoyé par le client
    GW->>PS: GET /internal/context?subject=... (signé en SERVICE)
    PS-->>GW: org A, ACTIVE, AGENT, sites [s1], modules
    GW->>QS: GET /api/queues + X-Auth-* + X-Auth-Timestamp + X-Auth-Signature
    QS->>QS: TenantContextFilter : HMAC valide, moins de 30 s, même méthode et même chemin
    QS->>DB: set_config('tiko.org_id','A'), set_config('tiko.site_ids','s1'), set_config('tiko.role','AGENT')
    QS->>DB: SELECT * FROM service_queue
    DB-->>QS: seulement les lignes où organization_id = A et site_id dans [s1]
    QS-->>GW: 200 les files du site s1
    GW-->>A: 200
```

## Diagramme 3 : le test qui découvre les endpoints

```mermaid
flowchart LR
    M[RequestMappingHandlerMapping<br/>liste de TOUS les endpoints]:::lib
    T[EndpointIsolationTest<br/>AppointmentIsolationTest<br/>PlatformEndpointIsolationTest]:::service
    C{Un cas d'attaque<br/>pour cet endpoint ?}:::service
    F[Build en échec]:::interdit
    A[Attaques : autre organisation,<br/>autre site, en-têtes forgés]:::service
    OK[403 / 404 / liste vide<br/>sinon échec]:::service

    M --> T --> C
    C -->|non| F
    C -->|oui| A --> OK

    classDef lib fill:#f3e8ff,stroke:#7e22ce,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef interdit fill:#fee2e2,stroke:#b91c1c,color:#111
```

## Comment le lire

- **Verrou 1, la passerelle** : seul `api-gateway` sait signer (clé partagée `TIKO_CONTEXT_KEY`). Le contexte vient de la base de la plateforme à **chaque** requête, jamais du navigateur.
- **Verrou 2, le garde central** (`TenantContextFilter`, dans `tiko-context`) : sans signature valide, 401. Il refuse aussi, pour **toutes** les écritures, une organisation qui n'est pas `ACTIVE` ou `PAST_DUE`, une adhésion en lecture seule, et toute écriture de `SUPPORT`. Aucun endpoint ne peut l'oublier.
- **Verrou 3, PostgreSQL** : chaque table métier a une policy `tenant_isolation` (`organization_id = tiko.org_id` et `site_id` dans `tiko.site_ids`), avec `FORCE ROW LEVEL SECURITY` et des rôles non superutilisateurs. Même une requête oubliée ne peut pas sortir du périmètre.
- Le **test de découverte** liste tous les endpoints réels et fait échouer le build si l'un d'eux n'a pas de cas d'attaque. Un second test (`ModuleDeclarationTest`) exige que chaque endpoint déclare son module (fichier [06](06-plans-et-modules.md)).

## Pour la soutenance

« L'isolation ne dépend pas de la discipline des développeurs : le contexte est signé par la passerelle, vérifié par un filtre commun, puis appliqué par la base elle-même. Et un test liste automatiquement tous les endpoints pour qu'aucun nouvel endpoint ne soit oublié. »

## A vérifier

- Les tables de la plateforme sont filtrées par organisation (policies dans `V2__row_level_security.sql`) ; le détail des policies par table n'est pas redessiné ici.
