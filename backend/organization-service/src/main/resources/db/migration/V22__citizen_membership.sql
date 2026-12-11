CREATE TABLE citizen_membership (
    organization_id uuid NOT NULL REFERENCES organization(id) ON DELETE CASCADE,
    subject text NOT NULL,
    email text NOT NULL,
    registered_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (organization_id, subject)
);
ALTER TABLE citizen_membership ENABLE ROW LEVEL SECURITY;
ALTER TABLE citizen_membership FORCE ROW LEVEL SECURITY;
CREATE POLICY own_enrollment ON citizen_membership USING (
    tiko_role()='CITIZEN' AND organization_id::text=tiko_org() AND subject=tiko_subject()
);
