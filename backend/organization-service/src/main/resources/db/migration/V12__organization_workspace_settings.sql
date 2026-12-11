ALTER TABLE organization
    ADD COLUMN workspace_name varchar(120),
    ADD COLUMN workspace_logo_url varchar(600) NOT NULL DEFAULT '',
    ADD COLUMN workspace_color varchar(7) NOT NULL DEFAULT '#1fa38a',
    ADD COLUMN workspace_contact_email varchar(254) NOT NULL DEFAULT '',
    ADD COLUMN workspace_contact_phone varchar(40) NOT NULL DEFAULT '',
    ADD COLUMN workspace_address varchar(200) NOT NULL DEFAULT '',
    ADD COLUMN workspace_opens_at time NOT NULL DEFAULT '09:00',
    ADD COLUMN workspace_closes_at time NOT NULL DEFAULT '17:00',
    ADD CONSTRAINT workspace_hours CHECK (workspace_opens_at < workspace_closes_at),
    ADD CONSTRAINT workspace_color_format CHECK (workspace_color ~ '^#[0-9a-fA-F]{6}$');
