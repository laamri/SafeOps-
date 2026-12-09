ALTER TABLE organization
    ADD COLUMN workspace_setup_step smallint NOT NULL DEFAULT 0 CHECK (workspace_setup_step BETWEEN 0 AND 3),
    ADD COLUMN workspace_setup_error varchar(64);
