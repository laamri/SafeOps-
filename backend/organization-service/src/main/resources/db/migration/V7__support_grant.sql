-- Support access: without a grant from the organization's ORG_ADMIN, the provider's staff see no
-- organization data. A grant expires (24 hours by default) and can be revoked; every use is
-- written to the organization's audit log (SUPPORT_ACCESS_USED).
CREATE TABLE support_grant (
    id              uuid         PRIMARY KEY,
    organization_id uuid         NOT NULL REFERENCES organization (id),
    granted_by      varchar(254) NOT NULL,
    granted_at      timestamptz  NOT NULL,
    expires_at      timestamptz  NOT NULL,
    revoked_at      timestamptz,
    revoked_by      varchar(254),
    CONSTRAINT support_grant_expiry CHECK (expires_at > granted_at)
);
CREATE INDEX support_grant_active ON support_grant (organization_id, expires_at) WHERE revoked_at IS NULL;

ALTER TABLE support_grant ENABLE ROW LEVEL SECURITY;
ALTER TABLE support_grant FORCE ROW LEVEL SECURITY;
CREATE POLICY platform_access ON support_grant USING (tiko_role() = 'PLATFORM') WITH CHECK (tiko_role() = 'PLATFORM');
CREATE POLICY tenant_read ON support_grant FOR SELECT USING (organization_id::text = tiko_org());
