-- The outboxes hold one organization's notices and change events: forced row-level security like
-- every tenant table. A request can only add to them; it never reads another organization's rows.
ALTER TABLE email_notice_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE email_notice_outbox FORCE ROW LEVEL SECURITY;
-- written inside the business transaction, whatever the caller (staff, citizen, job, trigger)
CREATE POLICY outbox_write ON email_notice_outbox FOR INSERT WITH CHECK (true);
-- read and removed by the relay only, which runs as OUTBOX_RELAY
CREATE POLICY outbox_relay ON email_notice_outbox
    USING (current_setting('tiko.role', true) = 'OUTBOX_RELAY')
    WITH CHECK (current_setting('tiko.role', true) = 'OUTBOX_RELAY');
-- the platform's purge of one organization
CREATE POLICY outbox_purge ON email_notice_outbox FOR DELETE
    USING (current_setting('tiko.role', true) = 'PURGE' AND organization_id = current_setting('tiko.org_id', true));

ALTER TABLE queue_change_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE queue_change_outbox FORCE ROW LEVEL SECURITY;
-- written inside the business transaction, whatever the caller (staff, citizen, job, trigger)
CREATE POLICY outbox_write ON queue_change_outbox FOR INSERT WITH CHECK (true);
-- read and removed by the relay only, which runs as OUTBOX_RELAY
CREATE POLICY outbox_relay ON queue_change_outbox
    USING (current_setting('tiko.role', true) = 'OUTBOX_RELAY')
    WITH CHECK (current_setting('tiko.role', true) = 'OUTBOX_RELAY');
-- the platform's purge of one organization
CREATE POLICY outbox_purge ON queue_change_outbox FOR DELETE
    USING (current_setting('tiko.role', true) = 'PURGE' AND organization_id = current_setting('tiko.org_id', true));
