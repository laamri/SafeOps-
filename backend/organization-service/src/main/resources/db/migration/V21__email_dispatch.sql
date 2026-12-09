-- V9 already maintains attempts, last_error and the legacy delivery status.
ALTER TABLE email_outbox ADD COLUMN smtp_accepted_at timestamptz,
    ADD COLUMN next_attempt_at timestamptz NOT NULL DEFAULT now();

SET LOCAL tiko.role = 'PLATFORM';

-- Preserve completed deliveries and keep previously failed messages out of automatic retries.
UPDATE email_outbox SET smtp_accepted_at = COALESCE(sent_at, created_at) WHERE status = 'SENT';
UPDATE email_outbox SET next_attempt_at = 'infinity' WHERE status = 'FAILED';

CREATE POLICY email_dispatch ON email_outbox
    USING (tiko_role()='EMAIL_DISPATCH') WITH CHECK (tiko_role()='EMAIL_DISPATCH');
