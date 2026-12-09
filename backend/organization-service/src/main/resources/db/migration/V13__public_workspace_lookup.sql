CREATE POLICY public_workspace_lookup ON organization FOR SELECT
    USING (tiko_role() = 'PUBLIC_WORKSPACE' AND id::text = tiko_lookup() AND status IN ('ACTIVE', 'PAST_DUE'));
