CREATE TABLE email_notice_receipt (
    id uuid PRIMARY KEY,
    organization_id uuid NOT NULL REFERENCES organization(id) ON DELETE CASCADE,
    received_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE email_notice_receipt ENABLE ROW LEVEL SECURITY;
ALTER TABLE email_notice_receipt FORCE ROW LEVEL SECURITY;
CREATE POLICY email_notice_receipt_platform ON email_notice_receipt
    USING (current_setting('tiko.role', true) = 'PLATFORM')
    WITH CHECK (current_setting('tiko.role', true) = 'PLATFORM');
