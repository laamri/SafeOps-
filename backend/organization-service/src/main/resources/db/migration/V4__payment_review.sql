-- A provider event ignored as stale (out of order) may still be a real payment: a human checks it.
ALTER TABLE webhook_event ADD COLUMN reviewed_at timestamptz;
ALTER TABLE webhook_event ADD COLUMN reviewed_by varchar(254);
ALTER TABLE webhook_event ADD COLUMN payment_id uuid;
CREATE INDEX webhook_event_to_review ON webhook_event (received_at) WHERE outcome = 'IGNORED_STALE' AND reviewed_at IS NULL;
