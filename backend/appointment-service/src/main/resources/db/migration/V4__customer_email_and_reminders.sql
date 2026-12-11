-- The customer's e-mail (optional) for the reminder e-mail (REMINDERS module), sent once.
ALTER TABLE appointment ADD COLUMN customer_email varchar(254);
ALTER TABLE appointment ADD COLUMN reminder_sent_at timestamptz;
CREATE INDEX appointment_reminders_due ON appointment (starts_at) WHERE status = 'BOOKED' AND reminder_sent_at IS NULL AND customer_email IS NOT NULL;

-- The reminder job works across organizations (no caller): it reads the appointments due and
-- marks them reminded, nothing else. The job checks each organization's plan (REMINDERS) itself.
CREATE POLICY reminder_job ON appointment
    USING (current_setting('tiko.role', true) = 'REMINDER_JOB')
    WITH CHECK (current_setting('tiko.role', true) = 'REMINDER_JOB');
