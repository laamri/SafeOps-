-- Phase 3: e-mails are delivered asynchronously (EmailQueued -> the e-mail consumer).
-- email_outbox keeps each e-mail with its delivery state: QUEUED, SENT, or FAILED after the last
-- retry (visible to the provider, without the recipient or the content).
ALTER TABLE email_outbox ADD COLUMN status varchar(16) NOT NULL DEFAULT 'QUEUED'
    CHECK (status IN ('QUEUED', 'SENT', 'FAILED'));
ALTER TABLE email_outbox ADD COLUMN attempts int NOT NULL DEFAULT 0;
ALTER TABLE email_outbox ADD COLUMN last_error varchar(500);
ALTER TABLE email_outbox ADD COLUMN sent_at timestamptz;
-- what the template was (organization-level, shown to the provider instead of the content)
ALTER TABLE email_outbox ADD COLUMN template varchar(64) NOT NULL DEFAULT '';
-- e-mails stored before: they were only ever simulated
UPDATE email_outbox SET status = 'SENT', sent_at = created_at;
CREATE INDEX email_outbox_failed ON email_outbox (created_at) WHERE status = 'FAILED';
