ALTER TABLE ticket DROP CONSTRAINT ticket_status_check;
ALTER TABLE ticket ADD CONSTRAINT ticket_status_check
    CHECK (status IN ('WAITING', 'CALLED', 'IN_SERVICE', 'SERVED', 'NO_SHOW', 'CANCELLED'));
ALTER TABLE ticket ADD COLUMN service_started_at timestamptz;
