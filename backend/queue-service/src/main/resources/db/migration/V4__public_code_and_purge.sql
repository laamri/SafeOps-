-- Customers reach a queue by its QR code: a random public code, never the organization or site id.
-- The organization's REAL status is checked on every ticket creation (platform-service, see
-- QueueService); this migration only gives the public flow and the purge their narrow access.

ALTER TABLE service_queue ADD COLUMN public_code varchar(32);
UPDATE service_queue SET public_code = substr(md5(random()::text || id::text || clock_timestamp()::text), 1, 12) WHERE public_code IS NULL;
ALTER TABLE service_queue ALTER COLUMN public_code SET NOT NULL;
ALTER TABLE service_queue ADD CONSTRAINT service_queue_public_code UNIQUE (public_code);

-- the public side reads ONE queue by its code, or ONE ticket by its id (an unguessable UUID held by
-- the customer); writes still need the organization and site context (tenant_isolation WITH CHECK)
CREATE POLICY public_lookup ON service_queue FOR SELECT
    USING (public_code = nullif(current_setting('tiko.lookup', true), ''));
CREATE POLICY public_lookup ON ticket FOR SELECT
    USING (id::text = nullif(current_setting('tiko.lookup', true), ''));

-- purge of a cancelled organization, asked by platform-service (SERVICE caller): that organization only
DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['establishment', 'service_queue', 'ticket', 'weekly_hours'] LOOP
        EXECUTE format($p$CREATE POLICY purge ON %I
            USING (current_setting('tiko.role', true) = 'PURGE' AND organization_id = current_setting('tiko.org_id', true))$p$, t);
    END LOOP;
END $$;
