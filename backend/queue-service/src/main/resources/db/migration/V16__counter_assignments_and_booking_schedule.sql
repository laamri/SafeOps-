ALTER TABLE establishment ADD COLUMN booking_schedule_configured boolean NOT NULL DEFAULT false;

ALTER TABLE ticket
    ADD COLUMN assigned_counter_id uuid,
    ADD COLUMN assigned_counter_name varchar(120);

CREATE UNIQUE INDEX uq_ticket_occupied_counter ON ticket (organization_id, assigned_counter_id)
    WHERE assigned_counter_id IS NOT NULL AND status IN ('CALLED', 'IN_SERVICE');
