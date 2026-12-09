ALTER TABLE ticket ADD COLUMN appointment_id uuid;
CREATE UNIQUE INDEX ticket_appointment_id ON ticket (appointment_id) WHERE appointment_id IS NOT NULL;
