CREATE TABLE tenant_domain (
    host varchar(253) PRIMARY KEY CHECK (host=lower(host)),
    organization_id uuid NOT NULL REFERENCES organization(id) ON DELETE CASCADE,
    challenge uuid NOT NULL DEFAULT gen_random_uuid(),
    state varchar(12) NOT NULL DEFAULT 'PENDING' CHECK (state IN ('PENDING','VERIFIED','ACTIVE')),
    UNIQUE (organization_id)
);
ALTER TABLE tenant_domain ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_domain FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_domain_own ON tenant_domain USING (organization_id::text=tiko_org())
    WITH CHECK (organization_id::text=tiko_org());
CREATE POLICY tenant_domain_edge_read ON tenant_domain FOR SELECT
    USING (tiko_role()='DOMAIN_EDGE' AND host=tiko_lookup() AND state IN ('VERIFIED','ACTIVE'));
CREATE POLICY tenant_domain_edge_write ON tenant_domain FOR UPDATE
    USING (tiko_role()='DOMAIN_EDGE' AND host=tiko_lookup() AND state IN ('VERIFIED','ACTIVE'))
    WITH CHECK (tiko_role()='DOMAIN_EDGE' AND host=tiko_lookup() AND state='ACTIVE');
CREATE POLICY organization_domain_lookup ON organization FOR SELECT
    USING (tiko_role()='DOMAIN_LOOKUP' AND status IN ('ACTIVE','PAST_DUE'));
CREATE POLICY tenant_domain_lookup ON tenant_domain FOR SELECT
    USING (tiko_role()='DOMAIN_LOOKUP' AND host=tiko_lookup() AND state='ACTIVE');
