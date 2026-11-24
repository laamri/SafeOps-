-- Found by the real-stack purge (phase 3, step 7): the purge of a cancelled organization runs as
-- the platform (PLATFORM context) and deletes its e-mail verifications and signup sessions, but no
-- policy let that role see those two tables. Row-level security made the deletes remove nothing,
-- then deleting the memberships failed on email_verification's foreign key: every organization
-- created through a real signup could not be purged. (The tests built organizations without a
-- signup, so they had no such rows.)
CREATE POLICY platform_access ON email_verification
    USING (tiko_role() = 'PLATFORM') WITH CHECK (tiko_role() = 'PLATFORM');
CREATE POLICY platform_access ON signup_session
    USING (tiko_role() = 'PLATFORM') WITH CHECK (tiko_role() = 'PLATFORM');

-- Same cause for the purge of the organization's published events: a DELETE ... WHERE must also
-- pass a SELECT policy, and only the relay could read the outbox. The platform may read published
-- events (organization-level data: e-mail ids, invoice numbers), never the waiting ones.
CREATE POLICY outbox_platform_purge_read ON event_outbox FOR SELECT
    USING (tiko_role() = 'PLATFORM' AND published_at IS NOT NULL);
