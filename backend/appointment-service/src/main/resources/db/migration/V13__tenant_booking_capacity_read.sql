CREATE POLICY booking_capacity_read ON appointment FOR SELECT
    USING (current_setting('tiko.role', true) = 'CAPACITY_READER'
        AND organization_id = current_setting('tiko.org_id', true));
