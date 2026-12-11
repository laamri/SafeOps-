CREATE POLICY public_organization_catalog ON service_queue FOR SELECT
    USING (current_setting('tiko.role', true) = 'PUBLIC_CATALOG'
           AND organization_id = current_setting('tiko.org_id', true));
