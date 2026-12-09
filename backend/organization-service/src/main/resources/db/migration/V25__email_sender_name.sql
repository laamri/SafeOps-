-- Display name of the sender. Set for notices to citizens (the organization's name), so the
-- citizen never sees the provider. NULL for platform mail to staff: the address alone is shown.
ALTER TABLE email_outbox ADD COLUMN sender_name varchar(120);
