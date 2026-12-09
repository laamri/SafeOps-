-- The expiry job's UPDATE filters on ticket columns, so PostgreSQL also checks the NEW row against
-- the SELECT policies. call_expiry_read only showed CALLED rows: every NO_SHOW / WAITING result was
-- refused ("new row violates row-level security policy") and an expired call kept its counter busy.
-- The job may now also see the rows it produces, still only those whose call has expired.
ALTER POLICY call_expiry_read ON ticket
    USING (current_setting('tiko.role', true)='CALL_EXPIRY_JOB'
        AND status IN ('CALLED','WAITING','NO_SHOW') AND call_expires_at <= now());
