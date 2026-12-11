-- From here on, organization_id means the ORGANIZATION (owned by platform-service) and site_id
-- the SITE. Until V1 organization_id held the establishment (site) id.
-- Legacy rows: each existing establishment is kept as its own organization, so isolation between
-- them is preserved. A fresh database has no rows.

ALTER TABLE appointment ADD COLUMN site_id varchar(128);
UPDATE appointment SET organization_id = establishment_id WHERE organization_id IS NULL;
UPDATE appointment SET site_id = establishment_id WHERE site_id IS NULL;
ALTER TABLE appointment ALTER COLUMN organization_id SET NOT NULL;
ALTER TABLE appointment ALTER COLUMN site_id SET NOT NULL;
ALTER TABLE appointment ADD CONSTRAINT appointment_site_is_establishment CHECK (site_id = establishment_id);
CREATE INDEX appointment_org_site_start ON appointment (organization_id, site_id, starts_at);

-- Customers have no account any more (they book with an e-mail, step 2B): the account id becomes
-- optional and the "one booking per account at a time" rule goes. Existing values are kept.
ALTER TABLE appointment ALTER COLUMN owner_subject DROP NOT NULL;
DROP INDEX IF EXISTS uq_appointment_booked_owner_start;

-- Row-level security: the central isolation guard (see tiko-context TenantDataSource).
-- A row is visible, and may be written, only for the caller's organization AND one of their sites.
ALTER TABLE appointment ENABLE ROW LEVEL SECURITY;
ALTER TABLE appointment FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON appointment
    USING (organization_id = current_setting('tiko.org_id', true)
           AND site_id = ANY (string_to_array(current_setting('tiko.site_ids', true), ',')))
    WITH CHECK (organization_id = current_setting('tiko.org_id', true)
           AND site_id = ANY (string_to_array(current_setting('tiko.site_ids', true), ',')));
