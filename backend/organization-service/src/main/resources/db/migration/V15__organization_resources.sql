CREATE TABLE organization_service_definition (
    organization_id uuid NOT NULL REFERENCES organization(id) ON DELETE CASCADE,
    id uuid NOT NULL,
    code varchar(32) NOT NULL,
    name varchar(120) NOT NULL,
    description varchar(1000) NOT NULL,
    prefix varchar(4) NOT NULL,
    duration_minutes integer NOT NULL CHECK (duration_minutes BETWEEN 1 AND 240),
    appointment_enabled boolean NOT NULL,
    walk_in_enabled boolean NOT NULL,
    active boolean NOT NULL,
    queue_id bigint,
    queue_code varchar(32),
    PRIMARY KEY (organization_id, id),
    UNIQUE (organization_id, queue_id),
    CHECK ((queue_id IS NULL) = (queue_code IS NULL)),
    UNIQUE (organization_id, code),
    CHECK (NOT active OR appointment_enabled OR walk_in_enabled)
);

CREATE TABLE organization_counter (
    organization_id uuid NOT NULL REFERENCES organization(id) ON DELETE CASCADE,
    id uuid NOT NULL,
    code varchar(32) NOT NULL,
    name varchar(120) NOT NULL,
    active boolean NOT NULL,
    PRIMARY KEY (organization_id, id),
    UNIQUE (organization_id, code)
);

CREATE TABLE organization_counter_service (
    organization_id uuid NOT NULL,
    counter_id uuid NOT NULL,
    service_id uuid NOT NULL,
    PRIMARY KEY (organization_id, counter_id, service_id),
    FOREIGN KEY (organization_id, counter_id) REFERENCES organization_counter(organization_id, id) ON DELETE CASCADE,
    FOREIGN KEY (organization_id, service_id) REFERENCES organization_service_definition(organization_id, id) ON DELETE CASCADE
);

ALTER TABLE membership ADD CONSTRAINT membership_organization_id_unique UNIQUE (organization_id, id);

CREATE TABLE organization_agent_service (
    organization_id uuid NOT NULL REFERENCES organization(id) ON DELETE CASCADE,
    membership_id uuid NOT NULL,
    service_id uuid NOT NULL,
    PRIMARY KEY (organization_id, membership_id, service_id),
    FOREIGN KEY (organization_id, membership_id) REFERENCES membership(organization_id, id) ON DELETE CASCADE,
    FOREIGN KEY (organization_id, service_id) REFERENCES organization_service_definition(organization_id, id) ON DELETE CASCADE
);

CREATE TABLE organization_agent_counter (
    organization_id uuid NOT NULL REFERENCES organization(id) ON DELETE CASCADE,
    membership_id uuid NOT NULL,
    counter_id uuid NOT NULL,
    PRIMARY KEY (organization_id, membership_id, counter_id),
    FOREIGN KEY (organization_id, membership_id) REFERENCES membership(organization_id, id) ON DELETE CASCADE,
    FOREIGN KEY (organization_id, counter_id) REFERENCES organization_counter(organization_id, id) ON DELETE CASCADE
);

DO $$
DECLARE relation text;
BEGIN
    FOREACH relation IN ARRAY ARRAY['organization_service_definition', 'organization_counter',
        'organization_counter_service', 'organization_agent_service', 'organization_agent_counter']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', relation);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', relation);
        EXECUTE format('CREATE POLICY own_organization ON %I USING (organization_id::text = tiko_org() OR tiko_role() = ''PLATFORM'') WITH CHECK (organization_id::text = tiko_org() OR tiko_role() = ''PLATFORM'')', relation);
    END LOOP;
END $$;
