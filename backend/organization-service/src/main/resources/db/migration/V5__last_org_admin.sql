-- An organization always keeps at least one active ORG_ADMIN, whatever path changes a membership
-- (deactivation, role change, removal): the database refuses the change that would leave none.
-- Not concerned: the platform's own purge of a cancelled organization (PLATFORM context, removes
-- every membership) and a database superuser (an operator, the tests' back door).

CREATE FUNCTION membership_keeps_an_admin() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF current_setting('is_superuser') = 'on' OR tiko_role() IS NOT DISTINCT FROM 'PLATFORM' THEN
        RETURN NULL;
    END IF;
    IF OLD.role = 'ORG_ADMIN' AND OLD.active
       AND NOT EXISTS (SELECT 1 FROM membership WHERE organization_id = OLD.organization_id AND role = 'ORG_ADMIN' AND active) THEN
        RAISE EXCEPTION 'an organization keeps at least one active ORG_ADMIN' USING ERRCODE = '23514', CONSTRAINT = 'last_org_admin';
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER membership_keeps_an_admin AFTER UPDATE OR DELETE ON membership
    FOR EACH ROW EXECUTE FUNCTION membership_keeps_an_admin();
