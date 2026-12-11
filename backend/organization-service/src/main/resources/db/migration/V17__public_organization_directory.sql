CREATE POLICY public_workspace_directory ON organization FOR SELECT
    USING (tiko_role() = 'PUBLIC_WORKSPACE' AND coalesce(tiko_lookup(), '') = '' AND status IN ('ACTIVE', 'PAST_DUE'));
