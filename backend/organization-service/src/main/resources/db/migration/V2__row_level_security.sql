-- Row-level security on every table that holds organization data (the central isolation guard).
-- The session values come from tiko-context TenantDataSource:
--   tiko.org_id    the caller's organization      tiko.site_ids  their sites (comma separated)
--   tiko.role      their role                     tiko.subject   their user id
--   tiko.lookup    one narrow extra key, used only to redeem a secret (token hash, signup id)
-- FORCE applies the policies to the table owner too, which is the role the service connects with.
-- No context = no row. The plan table holds reference data only and has no policy.

CREATE FUNCTION tiko_org() RETURNS text LANGUAGE sql STABLE AS $$ SELECT current_setting('tiko.org_id', true) $$;
CREATE FUNCTION tiko_sites() RETURNS text[] LANGUAGE sql STABLE AS $$ SELECT string_to_array(current_setting('tiko.site_ids', true), ',') $$;
CREATE FUNCTION tiko_role() RETURNS text LANGUAGE sql STABLE AS $$ SELECT current_setting('tiko.role', true) $$;
CREATE FUNCTION tiko_subject() RETURNS text LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('tiko.subject', true), '') $$;
CREATE FUNCTION tiko_lookup() RETURNS text LANGUAGE sql STABLE AS $$ SELECT nullif(current_setting('tiko.lookup', true), '') $$;

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['organization', 'site', 'membership', 'membership_site', 'email_verification',
                             'signup_session', 'email_outbox', 'audit_log'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
    END LOOP;
END $$;

-- membership_site: organization only (no reference to membership: avoids policy recursion)
CREATE POLICY tenant_isolation ON membership_site
    USING (organization_id::text = tiko_org())
    WITH CHECK (organization_id::text = tiko_org());

-- membership: in the caller's organization, an ORG_ADMIN sees everyone, others see themselves and
-- the members of their own sites. A user also sees their OWN memberships in any organization
-- (the gateway resolves "which organizations does this user belong to" that way).
CREATE POLICY tenant_isolation ON membership
    USING ((organization_id::text = tiko_org()
            AND (tiko_role() = 'ORG_ADMIN'
                 OR user_subject = tiko_subject()
                 OR EXISTS (SELECT 1 FROM membership_site ms
                            WHERE ms.membership_id = membership.id AND ms.site_id::text = ANY (tiko_sites()))))
           OR user_subject = tiko_subject())
    WITH CHECK (organization_id::text = tiko_org());

-- organization: the caller's own, or any organization the caller is a member of (read only)
CREATE POLICY tenant_isolation ON organization
    USING (id::text = tiko_org()
           OR EXISTS (SELECT 1 FROM membership m WHERE m.organization_id = organization.id AND m.user_subject = tiko_subject()))
    WITH CHECK (id::text = tiko_org());

-- site: the caller's organization AND (ORG_ADMIN, who is assigned to all sites, or one of their sites).
-- Only an ORG_ADMIN creates or changes sites.
CREATE POLICY tenant_isolation ON site
    USING (organization_id::text = tiko_org() AND (tiko_role() = 'ORG_ADMIN' OR id::text = ANY (tiko_sites())))
    WITH CHECK (organization_id::text = tiko_org() AND tiko_role() = 'ORG_ADMIN');

-- secrets redeemed before the caller has a context: visible by the hash of the secret only
CREATE POLICY tenant_isolation ON email_verification
    USING (organization_id::text = tiko_org() OR token_hash = tiko_lookup())
    WITH CHECK (organization_id::text = tiko_org());

CREATE POLICY tenant_isolation ON signup_session
    USING (organization_id::text = tiko_org() OR id::text = tiko_lookup())
    WITH CHECK (organization_id::text = tiko_org());

CREATE POLICY tenant_isolation ON email_outbox
    USING (organization_id::text = tiko_org())
    WITH CHECK (organization_id::text = tiko_org());

CREATE POLICY tenant_isolation ON audit_log
    USING (organization_id::text = tiko_org())
    WITH CHECK (organization_id::text = tiko_org());
