-- An organization inserted without a handle (an import, a script, a test fixture) still gets an
-- address: org-<first 16 hex digits of its id>, the same fallback as the signup. Renamed later.
CREATE FUNCTION organization_default_handle() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.handle IS NULL THEN
        NEW.handle := 'org-' || left(replace(NEW.id::text, '-', ''), 16);
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER organization_default_handle BEFORE INSERT ON organization
    FOR EACH ROW EXECUTE FUNCTION organization_default_handle();
