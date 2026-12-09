ALTER TABLE ticket ADD COLUMN reserved_agent_subject varchar(255);
ALTER TABLE ticket ADD COLUMN call_expires_at timestamptz;

CREATE TABLE agent_desk (
    organization_id varchar(64) NOT NULL,
    agent_subject varchar(255) NOT NULL,
    counter_id uuid NOT NULL,
    expires_at timestamptz NOT NULL,
    paused boolean NOT NULL DEFAULT false,
    PRIMARY KEY (organization_id, agent_subject),
    UNIQUE (organization_id, counter_id)
);

ALTER TABLE agent_desk ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent_desk FORCE ROW LEVEL SECURITY;
CREATE POLICY desk_tenant ON agent_desk USING (organization_id = current_setting('tiko.org_id', true))
    WITH CHECK (organization_id = current_setting('tiko.org_id', true));
