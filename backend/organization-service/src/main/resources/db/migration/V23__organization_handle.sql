-- A readable address per organization: <handle>.<TIKO_TENANT_DOMAIN> (fit.localhost, fit.tiko.ma).
-- The UUID stays the tenant key everywhere else; the handle only names the address and can change.
ALTER TABLE organization ADD COLUMN handle varchar(40);

-- Backfill: a slug of the name, made unique with the start of the id when two names collide.
-- organization has FORCED row-level security: the owner itself is filtered, so the backfill
-- lifts the force for its own statement only.
ALTER TABLE organization NO FORCE ROW LEVEL SECURITY;
WITH base AS (
    SELECT id, trim(BOTH '-' FROM left(regexp_replace(lower(coalesce(workspace_name, name)), '[^a-z0-9]+', '-', 'g'), 30)) AS slug
    FROM organization
), ranked AS (
    SELECT id, slug, row_number() OVER (PARTITION BY slug ORDER BY id) AS rank FROM base
)
UPDATE organization o
SET handle = CASE
    WHEN length(r.slug) < 3 OR r.slug IN ('www','api','app','auth','admin','tiko','mail','portal','static','assets','platform','localhost')
        THEN 'org-' || left(o.id::text, 8)
    WHEN r.rank > 1 THEN r.slug || '-' || left(o.id::text, 6)
    ELSE r.slug END
FROM ranked r WHERE r.id = o.id;
ALTER TABLE organization FORCE ROW LEVEL SECURITY;

ALTER TABLE organization ALTER COLUMN handle SET NOT NULL;
ALTER TABLE organization ADD CONSTRAINT organization_handle_format
    CHECK (handle ~ '^[a-z0-9](?:[a-z0-9-]{1,38}[a-z0-9])$');
CREATE UNIQUE INDEX organization_handle_unique ON organization (handle);

-- The domain lookup (gateway, by Host) may find an active organization by its handle.
CREATE POLICY organization_handle_lookup ON organization FOR SELECT
    USING (tiko_role() = 'DOMAIN_LOOKUP' AND handle = tiko_lookup() AND status IN ('ACTIVE','PAST_DUE'));

-- The platform mirrors memberships and tenant origins into Keycloak: it reads them, never writes.
CREATE POLICY platform_read ON organization FOR SELECT USING (tiko_role() = 'PLATFORM');
CREATE POLICY platform_read ON membership FOR SELECT USING (tiko_role() = 'PLATFORM');
CREATE POLICY platform_read ON citizen_membership FOR SELECT USING (tiko_role() = 'PLATFORM');
CREATE POLICY platform_read ON tenant_domain FOR SELECT USING (tiko_role() = 'PLATFORM');

-- No public directory of the organizations: a citizen reaches an organization by its own address only.
DROP POLICY public_workspace_directory ON organization;
