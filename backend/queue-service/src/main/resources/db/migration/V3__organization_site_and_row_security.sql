-- From here on, organization_id means the ORGANIZATION (the paying client, owned by
-- platform-service) and site_id the SITE. Until V2 organization_id held the establishment's own
-- id (the site). Every tenant table gets both columns, then row-level security.
--
-- Legacy rows: each existing establishment is kept as its own organization (organization_id
-- keeps the value it had), so isolation between them is preserved. A fresh database has no rows.

-- 1. establishment: this service's anchor for a site (id = the platform site id)
ALTER TABLE establishment ADD COLUMN site_id varchar(64);
UPDATE establishment SET site_id = id WHERE site_id IS NULL;
UPDATE establishment SET organization_id = id WHERE organization_id IS NULL;
ALTER TABLE establishment ALTER COLUMN site_id SET NOT NULL;
ALTER TABLE establishment ALTER COLUMN organization_id SET NOT NULL;
ALTER TABLE establishment ADD CONSTRAINT establishment_site_is_id CHECK (site_id = id);
ALTER TABLE establishment ADD CONSTRAINT establishment_tenant UNIQUE (id, organization_id);

-- 2. queues
ALTER TABLE service_queue ADD COLUMN organization_id varchar(64);
ALTER TABLE service_queue ADD COLUMN site_id varchar(64);
UPDATE service_queue q SET organization_id = e.organization_id, site_id = e.id
FROM establishment e WHERE e.id = q.establishment_id;
UPDATE service_queue SET is_open = true WHERE is_open IS NULL;
ALTER TABLE service_queue ALTER COLUMN organization_id SET NOT NULL;
ALTER TABLE service_queue ALTER COLUMN site_id SET NOT NULL;
ALTER TABLE service_queue ALTER COLUMN is_open SET NOT NULL;
ALTER TABLE service_queue ADD CONSTRAINT service_queue_site_is_establishment CHECK (site_id = establishment_id);
-- a queue belongs to the organization of its site, by construction
ALTER TABLE service_queue ADD CONSTRAINT service_queue_tenant_fk
    FOREIGN KEY (establishment_id, organization_id) REFERENCES establishment (id, organization_id);
ALTER TABLE service_queue ADD CONSTRAINT service_queue_tenant UNIQUE (id, organization_id, site_id);
CREATE INDEX service_queue_org_site ON service_queue (organization_id, site_id);

-- 3. tickets
ALTER TABLE ticket ADD COLUMN site_id varchar(64);
UPDATE ticket t SET organization_id = q.organization_id, site_id = q.site_id
FROM service_queue q WHERE q.id = t.queue_id;
ALTER TABLE ticket ALTER COLUMN organization_id SET NOT NULL;
ALTER TABLE ticket ALTER COLUMN site_id SET NOT NULL;
-- a ticket belongs to the organization and site of its queue, by construction
ALTER TABLE ticket ADD CONSTRAINT ticket_tenant_fk
    FOREIGN KEY (queue_id, organization_id, site_id) REFERENCES service_queue (id, organization_id, site_id);
CREATE INDEX ticket_org_site ON ticket (organization_id, site_id);

-- 4. weekly hours
ALTER TABLE weekly_hours ADD COLUMN organization_id varchar(64);
ALTER TABLE weekly_hours ADD COLUMN site_id varchar(64);
UPDATE weekly_hours h SET organization_id = e.organization_id, site_id = e.id
FROM establishment e WHERE e.id = h.establishment_id;
ALTER TABLE weekly_hours ALTER COLUMN organization_id SET NOT NULL;
ALTER TABLE weekly_hours ALTER COLUMN site_id SET NOT NULL;
ALTER TABLE weekly_hours ADD CONSTRAINT weekly_hours_site_is_establishment CHECK (site_id = establishment_id);
ALTER TABLE weekly_hours ADD CONSTRAINT weekly_hours_tenant_fk
    FOREIGN KEY (establishment_id, organization_id) REFERENCES establishment (id, organization_id);

-- 5. Row-level security: the central isolation guard.
-- tiko.org_id and tiko.site_ids are written into the session for every connection the service
-- takes (tiko-context TenantDataSource). A row is visible, and may be written, only if it belongs
-- to the caller's organization AND to one of the caller's sites. FORCE makes it apply to the
-- table owner too, which is the role the service connects with. No context = no row.
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['establishment', 'service_queue', 'ticket', 'weekly_hours'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
        EXECUTE format($p$CREATE POLICY tenant_isolation ON %I
            USING (organization_id = current_setting('tiko.org_id', true)
                   AND site_id = ANY (string_to_array(current_setting('tiko.site_ids', true), ',')))
            WITH CHECK (organization_id = current_setting('tiko.org_id', true)
                   AND site_id = ANY (string_to_array(current_setting('tiko.site_ids', true), ',')))$p$, t);
    END LOOP;
END $$;
