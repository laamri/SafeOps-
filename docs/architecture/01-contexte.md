# 01 · Contexte : qui utilise Tiko

**Ce qu'on a déjà vu** : rien encore, c'est le point de départ ([index](README.md)).

**Ce qu'on ajoute ici** : les trois niveaux d'utilisateurs et les deux systèmes externes, en voyant Tiko comme une seule boîte.

```mermaid
flowchart LR
    P([Équipe du fournisseur<br/>SUPER_ADMIN, SUPPORT]):::acteur
    O([Équipe d'une organisation<br/>ORG_ADMIN, MANAGER, AGENT]):::acteur
    C([Clients finaux<br/>sans compte]):::acteur
    T[Tiko]:::service
    ST[Stripe<br/>mode TEST]:::externe
    SM[Serveur SMTP]:::externe

    P -->|console fournisseur : statuts, paiements à revoir, e-mails en échec| T
    O -->|sites, équipe, files, guichet, rendez-vous, facturation| T
    C -->|QR code : ticket, suivi, réservation| T
    T -->|ouvre un paiement| ST
    ST -->|webhook signé : paiement reçu| T
    T -.->|e-mails : vérification, facturation, rappels| SM
    SM -.-> O
    SM -.-> C

    classDef acteur fill:#fef3c7,stroke:#b45309,color:#111
    classDef service fill:#dcfce7,stroke:#15803d,color:#111
    classDef externe fill:#ffffff,stroke:#6b7280,stroke-dasharray:5 5,color:#111
```

## Comment le lire

- À gauche, les trois niveaux : le **fournisseur** exploite Tiko, une **organisation** l'utilise pour son travail, ses **clients finaux** n'ont pas de compte.
- Les clients finaux n'utilisent qu'un lien (QR code, lien de suivi, lien de gestion d'un rendez-vous).
- **Stripe** encaisse les abonnements des organisations (mode TEST uniquement ; sans clés, un faux fournisseur `FakePaymentProvider` le remplace). La carte bancaire ne passe jamais par Tiko.
- Le **serveur SMTP** envoie les e-mails ; par défaut il est simulé (`PLATFORM_EMAIL_MODE=fake`).

## Pour la soutenance

« Tiko a trois niveaux d'utilisateurs : l'éditeur, les organisations clientes et leurs propres clients, qui n'ont pas de compte. Tiko ne parle qu'à deux systèmes externes : Stripe pour les paiements et un serveur SMTP pour les e-mails. »
