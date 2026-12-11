CREATE TABLE staff_invitation (
    token_hash varchar(64) PRIMARY KEY,
    organization_id uuid NOT NULL REFERENCES organization(id) ON DELETE CASCADE,
    email varchar(254) NOT NULL,
    name varchar(120) NOT NULL,
    role varchar(20) NOT NULL CHECK (role IN ('AGENT','MANAGER')),
    expires_at timestamptz NOT NULL,
    used_at timestamptz
);
ALTER TABLE staff_invitation ENABLE ROW LEVEL SECURITY;
ALTER TABLE staff_invitation FORCE ROW LEVEL SECURITY;
CREATE POLICY invitation_org ON staff_invitation USING (organization_id::text=tiko_org())
    WITH CHECK (organization_id::text=tiko_org());
CREATE POLICY invitation_lookup ON staff_invitation FOR SELECT
    USING (tiko_role()='IDENTITY' AND token_hash=tiko_lookup());
