ALTER TABLE appointment ADD COLUMN booked_service_name varchar(80);

CREATE INDEX appointment_owner ON appointment (owner_subject, starts_at)
    WHERE owner_subject IS NOT NULL;

CREATE POLICY citizen_appointments ON appointment FOR SELECT
    USING (current_setting('tiko.role', true) = 'CITIZEN'
           AND owner_subject = nullif(current_setting('tiko.subject', true), ''));
