ALTER TABLE ticket ADD COLUMN expired_calls integer NOT NULL DEFAULT 0;
ALTER POLICY call_expiry_write ON ticket
    WITH CHECK (current_setting('tiko.role', true)='CALL_EXPIRY_JOB'
        AND status IN ('WAITING','NO_SHOW') AND call_expires_at <= now());
