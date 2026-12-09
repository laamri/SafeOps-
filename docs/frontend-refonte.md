# Refonte des espaces Tiko

- Administrateur : /app/operations et les onglets supervision, counters, services et sharing. Les chemins historiques /app/counter et /app/resources redirigent selon le rôle. La grille emploie PUT /api/platform/workspace/counter-links avec la configuration de départ et les valeurs souhaitées. Organization refuse les écritures concurrentes et les références hors organisation.
- Agent : /app/station réconcilie le poste via POST /api/queues/agent-desk. Organization fournit à Queue les guichets et prestations autorisés. Queue verrouille la sélection par tenant, réserve le ticket pour le poste et son agent, et expire les appels arrivés à échéance. Les appels par poste configuré sont uniquement automatiques.
- Citoyen : /citizen/services, /citizen/arrival, /citizen et /ticket/:id. Appointment renvoie les disponibilités par rendez-vous détenu et déplace la réservation sous le même verrou que les créations. Le suivi anonyme conserve le lien privé existant.
- Capacité : Appointment cherche une affectation virtuelle compatible pour les réservations qui se chevauchent. La capacité des prestations configurées vient des associations actives et des agents habilités dans Organization. Les anciennes files sans guichets configurés utilisent la capacité historique par file.

## Contrats complémentaires

| Service | État |
|---|---|
| Notification | Notification reçoit les invalidations versionnées via RabbitMQ. Le navigateur les reçoit par SSE et relit son instantané REST. La reprise utilise Last-Event-ID et un historique borné en mémoire. Après redémarrage ou dépassement de l’historique, le flux demande une resynchronisation REST. |
| Organization | Les guichets et prestations peuvent définir des plages quotidiennes spécifiques. Les rendez-vous combinent le calendrier existant, les plages spécifiques et les compétences configurées. `TIKO_QUEUE_WALK_IN_CAPACITY_RESERVE_PERCENT` peut préserver une part de la capacité opérationnelle pour les visites sans rendez-vous. La réservation de créneaux conserve son calcul de capacité partagée. |
| Queue | La priorité RDV est un avantage temporel configurable. L’expiration marque une absence par défaut. `TIKO_QUEUE_REQUEUE_EXPIRED_ONCE=true` autorise un retour en file unique. Les arrivées assistées avec ou sans rendez-vous sont tracées côté serveur. |
| Estimation | La projection est recalculée à la lecture. Elle tient compte des postes compatibles présents. La projection ajoute la charge visible des autres files partageant ces postes. Elle reste indicative. La prévision de présence future reste à intégrer. |

Pour vérifier les migrations sur une copie d'une base existante, relancer avec `docker compose up -d --build --wait` en préservant les volumes. Tester ensuite deux comptes agent avec un guichet commun et deux prestations, puis déclencher deux demandes de réservation concurrentes sur ce guichet.
