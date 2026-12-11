ALTER TABLE organization_counter ADD COLUMN opens_at time, ADD COLUMN closes_at time,
    ADD CONSTRAINT counter_hours CHECK ((opens_at IS NULL AND closes_at IS NULL) OR
       (opens_at IS NOT NULL AND closes_at IS NOT NULL AND opens_at < closes_at));
ALTER TABLE organization_service_definition ADD COLUMN opens_at time, ADD COLUMN closes_at time,
    ADD CONSTRAINT service_hours CHECK ((opens_at IS NULL AND closes_at IS NULL) OR
       (opens_at IS NOT NULL AND closes_at IS NOT NULL AND opens_at < closes_at));
