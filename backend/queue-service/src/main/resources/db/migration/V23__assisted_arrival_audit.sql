CREATE TABLE assisted_arrival_audit (
    ticket_id uuid PRIMARY KEY REFERENCES ticket(id) ON DELETE CASCADE,
    organization_id varchar(64) NOT NULL,
    actor varchar(255) NOT NULL,
    audited_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE assisted_arrival_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE assisted_arrival_audit FORCE ROW LEVEL SECURITY;
CREATE POLICY assisted_arrival_write ON assisted_arrival_audit FOR INSERT
    WITH CHECK (organization_id=current_setting('tiko.org_id', true));
