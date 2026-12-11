ALTER TABLE appointment
    ADD COLUMN expected_duration_minutes integer NOT NULL DEFAULT 30
        CHECK (expected_duration_minutes BETWEEN 1 AND 240);
