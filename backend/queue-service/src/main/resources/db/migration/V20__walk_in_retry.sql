ALTER TABLE ticket ADD COLUMN walk_in_request_id uuid;
CREATE UNIQUE INDEX ticket_walk_in_request ON ticket (queue_id, walk_in_request_id) WHERE walk_in_request_id IS NOT NULL;
