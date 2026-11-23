-- Step 2D.2: public booking by e-mail, managed by a link.
--
-- manage_hash: SHA-256 of the random token in the customer's management link (256 bits); the
-- token itself is never stored. queue_code: the public code the appointment was booked through,
-- to offer the same queue's free slots when the customer moves it.
ALTER TABLE appointment ADD COLUMN manage_hash varchar(64);
ALTER TABLE appointment ADD COLUMN queue_code varchar(32);
CREATE UNIQUE INDEX appointment_manage_hash ON appointment (manage_hash) WHERE manage_hash IS NOT NULL;
-- the per-e-mail limit counts the active (BOOKED) appointments of one address in one organization
CREATE INDEX appointment_active_by_email ON appointment (organization_id, lower(customer_email)) WHERE status = 'BOOKED';
CREATE INDEX appointment_queue_slots ON appointment (queue_id, starts_at) WHERE status = 'BOOKED';

-- the public side reads ONE appointment by the hash of its management token; writes still need
-- the organization and site context (tenant_isolation WITH CHECK)
CREATE POLICY public_lookup ON appointment FOR SELECT
    USING (manage_hash = nullif(current_setting('tiko.lookup', true), ''));
