CREATE INDEX ticket_due_call ON ticket (call_expires_at) WHERE status='CALLED' AND call_expires_at IS NOT NULL;

CREATE POLICY call_expiry_read ON ticket FOR SELECT
    USING (current_setting('tiko.role', true)='CALL_EXPIRY_JOB' AND status='CALLED' AND call_expires_at <= now());
CREATE POLICY call_expiry_write ON ticket FOR UPDATE
    USING (current_setting('tiko.role', true)='CALL_EXPIRY_JOB' AND status='CALLED' AND call_expires_at <= now())
    WITH CHECK (current_setting('tiko.role', true)='CALL_EXPIRY_JOB' AND status='NO_SHOW' AND call_expires_at <= now());
