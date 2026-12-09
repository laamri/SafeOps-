CREATE TABLE email_notice_outbox (
    id uuid PRIMARY KEY,
    organization_id varchar(64) NOT NULL,
    recipient varchar(254) NOT NULL,
    subject varchar(200) NOT NULL,
    body text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX email_notice_outbox_delivery_order ON email_notice_outbox (created_at, id);
