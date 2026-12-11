CREATE TABLE appointment_assisted_arrival (
    appointment_id uuid PRIMARY KEY REFERENCES appointment(id) ON DELETE CASCADE,
    actor varchar(255) NOT NULL,
    audited_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE appointment_assisted_arrival ENABLE ROW LEVEL SECURITY;
ALTER TABLE appointment_assisted_arrival FORCE ROW LEVEL SECURITY;
CREATE POLICY assisted_appointment_write ON appointment_assisted_arrival FOR INSERT
    WITH CHECK (EXISTS (SELECT 1 FROM appointment WHERE id=appointment_id));
