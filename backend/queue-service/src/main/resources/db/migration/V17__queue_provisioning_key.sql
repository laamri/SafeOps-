ALTER TABLE service_queue ADD COLUMN service_definition_id uuid;

CREATE UNIQUE INDEX uq_queue_service_definition ON service_queue (organization_id, service_definition_id)
    WHERE service_definition_id IS NOT NULL;
