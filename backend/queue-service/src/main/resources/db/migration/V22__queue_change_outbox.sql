CREATE TABLE queue_change_outbox (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id varchar(64) NOT NULL,
    queue_id bigint,
    ticket_id uuid,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX queue_change_outbox_order ON queue_change_outbox (created_at, id);

CREATE FUNCTION queue_record_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_TABLE_NAME = 'ticket' THEN
        IF TG_OP = 'UPDATE' AND (OLD.status, OLD.queue_id, OLD.departed_at, OLD.assigned_counter_id)
            IS NOT DISTINCT FROM (NEW.status, NEW.queue_id, NEW.departed_at, NEW.assigned_counter_id) THEN
            RETURN NULL;
        END IF;
        IF TG_OP = 'UPDATE' AND OLD.queue_id IS DISTINCT FROM NEW.queue_id THEN
            INSERT INTO queue_change_outbox (organization_id, queue_id) VALUES (OLD.organization_id, OLD.queue_id);
        END IF;
        INSERT INTO queue_change_outbox (organization_id, queue_id, ticket_id)
            VALUES (NEW.organization_id, NEW.queue_id, NEW.id);
    ELSIF TG_TABLE_NAME = 'service_queue' THEN
        IF (OLD.is_open, OLD.name, OLD.avg_service_minutes) IS DISTINCT FROM
           (NEW.is_open, NEW.name, NEW.avg_service_minutes) THEN
            INSERT INTO queue_change_outbox (organization_id, queue_id) VALUES (NEW.organization_id, NEW.id);
        END IF;
    ELSIF TG_OP = 'DELETE' THEN
        INSERT INTO queue_change_outbox (organization_id) VALUES (OLD.organization_id);
    ELSIF TG_OP = 'INSERT' THEN
        INSERT INTO queue_change_outbox (organization_id) VALUES (NEW.organization_id);
    ELSIF (OLD.counter_id, OLD.paused, OLD.queue_ids) IS DISTINCT FROM (NEW.counter_id, NEW.paused, NEW.queue_ids) THEN
        INSERT INTO queue_change_outbox (organization_id) VALUES (NEW.organization_id);
    END IF;
    RETURN NULL;
END $$;

CREATE TRIGGER ticket_change AFTER INSERT OR UPDATE ON ticket
    FOR EACH ROW EXECUTE FUNCTION queue_record_change();
CREATE TRIGGER queue_change AFTER UPDATE ON service_queue
    FOR EACH ROW EXECUTE FUNCTION queue_record_change();
CREATE TRIGGER desk_change AFTER INSERT OR UPDATE OR DELETE ON agent_desk
    FOR EACH ROW EXECUTE FUNCTION queue_record_change();
