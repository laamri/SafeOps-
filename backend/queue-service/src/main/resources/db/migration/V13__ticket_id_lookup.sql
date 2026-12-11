CREATE POLICY public_ticket_id_lookup ON ticket FOR SELECT
    USING (tracking_hash IS NULL AND id::text = nullif(current_setting('tiko.lookup', true), ''));
