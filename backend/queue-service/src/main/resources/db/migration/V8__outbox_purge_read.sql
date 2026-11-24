-- Found by the real-stack purge (phase 3, step 7): deleting an organization's published events
-- (policy outbox_purge, FOR DELETE) removed nothing, because a DELETE ... WHERE must also pass a
-- SELECT policy and only the relay could read the outbox. The PURGE context may now read exactly
-- the rows it deletes: that organization's published events.
CREATE POLICY outbox_purge_read ON event_outbox FOR SELECT
    USING (current_setting('tiko.role', true) = 'PURGE' AND organization_id = current_setting('tiko.org_id', true)
           AND published_at IS NOT NULL);
