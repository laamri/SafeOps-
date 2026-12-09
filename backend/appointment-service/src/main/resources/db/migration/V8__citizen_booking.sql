ALTER TABLE appointment ADD COLUMN booking_token uuid;
CREATE UNIQUE INDEX appointment_booking_token ON appointment (booking_token) WHERE booking_token IS NOT NULL;

CREATE POLICY public_booking_lookup ON appointment FOR SELECT
    USING (booking_token::text = nullif(current_setting('tiko.lookup', true), ''));
