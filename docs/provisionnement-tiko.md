# Provisionnement et activation des tenants

## Onboarding

Docker Compose démarre le service Onboarding sur le réseau interne. La passerelle transmet uniquement la route POST /api/onboarding/workspace. Le service contrôle le contexte signé, puis Organization vérifie l’adhésion et le statut dans le registre. Les répétitions visent le même espace. Le registre, Keycloak, les invitations et la facturation conservent leurs propriétaires actuels. L’ancien secret de démonstration a été retiré du module. S’il a été réellement utilisé, le révoquer dans l’environnement concerné.

## PostgreSQL

La commande ponctuelle `java -jar app.jar provision-database <uuid>` crée une base `tiko_<uuid sans tirets>` et applique les vraies migrations Flyway dans les schémas queue et appointment. Elle n’est jamais lancée par le serveur web. Répéter sur une base de test permet de vérifier l’idempotence et Flyway validate. Les bases et volumes existants ne sont pas réinitialisés.

Variables du processus ponctuel, à injecter depuis le mécanisme de secrets de l’environnement de test.

- TIKO_TENANT_JDBC_BASE : URL JDBC serveur avec barre oblique finale.
- TIKO_TENANT_PROVISIONER_USER et TIKO_TENANT_PROVISIONER_PASSWORD : compte de provisionnement autorisé à créer une base et des schémas et à accorder les droits.
- TIKO_TENANT_QUEUE_MIGRATOR_USER et TIKO_TENANT_QUEUE_MIGRATOR_PASSWORD, TIKO_TENANT_QUEUE_APP_USER et TIKO_TENANT_QUEUE_APP_PASSWORD.
- TIKO_TENANT_APPOINTMENT_MIGRATOR_USER et TIKO_TENANT_APPOINTMENT_MIGRATOR_PASSWORD, TIKO_TENANT_APPOINTMENT_APP_USER et TIKO_TENANT_APPOINTMENT_APP_PASSWORD.

Créer des rôles distincts et dédiés à la base de test. Le provisionneur refuse les rôles d’exécution et de migration privilégiés. Les rôles d’exécution reçoivent les droits sur leur propre schéma. La commande ne transfère aucune donnée et ne change pas les routes. Il reste à intégrer le routage et l’annuaire des identifiants publics, puis à vérifier la copie des données et un retour arrière avant une bascule.

## Domaine personnalisé

Renseigner TIKO_TENANT_EDGE_URL avec l’origine HTTPS fixe du contrôleur d’infrastructure. Il doit accepter POST /internal/domains/readiness signé par organization-service. Pour tenantId, host et challenge reçus, il renvoie ces mêmes valeurs et les booléens routingReady, tlsValid et oidcReady. Un retour négatif conserve le domaine au statut vérifié. Le contrôle DNS continue de se faire depuis le registre. Le navigateur peut relancer la vérification. L’appel interne domain-activated exige le nom et l’UUID du challenge actuel et refait la vérification auprès du contrôleur.

Le contrôleur externe, le routage HTTPS, le certificat et l’autorisation du callback Keycloak restent nécessaires pour activer un domaine réel.
