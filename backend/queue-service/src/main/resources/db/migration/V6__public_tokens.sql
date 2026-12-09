-- Step 2D.1: the customer's side, hardened.
--
-- 1. Public codes (what the QR code carries) are 20 characters from a CSPRNG (ServiceQueue). The
--    codes V4 made from md5(random()) are short and not cryptographically random: replaced here by
--    24 hex characters of gen_random_uuid() (PostgreSQL's strong random). A code printed before
--    this migration must be printed again.
UPDATE service_queue
SET public_code = substr(replace(gen_random_uuid()::text, '-', ''), 1, 12) || substr(replace(gen_random_uuid()::text, '-', ''), 1, 12)
WHERE length(public_code) < 20;

-- 2. A ticket is followed by a random token the customer holds (256 bits), never by its id (which
--    staff see). Only its SHA-256 is stored. The device hash caps the active tickets of one device.
ALTER TABLE ticket ADD COLUMN tracking_hash varchar(64);
ALTER TABLE ticket ADD COLUMN device_hash varchar(64);
CREATE UNIQUE INDEX ticket_tracking_hash ON ticket (tracking_hash) WHERE tracking_hash IS NOT NULL;
CREATE INDEX ticket_active_by_device ON ticket (queue_id, device_hash) WHERE status IN ('WAITING', 'CALLED');

-- the public side reads ONE ticket by the hash of its tracking token (no longer by its id)
DROP POLICY public_lookup ON ticket;
CREATE POLICY public_lookup ON ticket FOR SELECT
    USING (tracking_hash = nullif(current_setting('tiko.lookup', true), ''));
