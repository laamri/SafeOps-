-- Phase 3: asynchronous messaging (tiko-messaging, docs/MESSAGING.md).
--
-- event_outbox: an event is written here in the transaction of the change it describes; the outbox
-- relay publishes it to RabbitMQ afterwards (at least once) and deletes it a day after publishing.
-- Row-level security: every caller may ADD an event (an event leaks nothing to its writer), only
-- the relay (role OUTBOX_RELAY) reads, marks and deletes them.
CREATE TABLE event_outbox (
    seq             bigint       GENERATED ALWAYS AS IDENTITY,
    id              uuid         PRIMARY KEY,
    type            varchar(64)  NOT NULL,
    version         int          NOT NULL,
    organization_id varchar(64)  NOT NULL DEFAULT '',
    occurred_at     timestamptz  NOT NULL,
    payload         text         NOT NULL,
    created_at      timestamptz  NOT NULL,
    published_at    timestamptz,
    attempts        int          NOT NULL DEFAULT 0,
    last_error      varchar(500)
);
CREATE INDEX event_outbox_waiting ON event_outbox (seq) WHERE published_at IS NULL;
ALTER TABLE event_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE event_outbox FORCE ROW LEVEL SECURITY;
CREATE POLICY outbox_write ON event_outbox FOR INSERT WITH CHECK (true);
CREATE POLICY outbox_relay ON event_outbox
    USING (current_setting('tiko.role', true) = 'OUTBOX_RELAY')
    WITH CHECK (current_setting('tiko.role', true) = 'OUTBOX_RELAY');
-- the purge of a cancelled organization removes its events that were already published
CREATE POLICY outbox_purge ON event_outbox FOR DELETE
    USING (current_setting('tiko.role', true) = 'PURGE' AND organization_id = current_setting('tiko.org_id', true)
           AND published_at IS NOT NULL);

-- processed_event: what each consumer of this service already processed (idempotency). No
-- organization data: event ids only.
CREATE TABLE processed_event (
    event_id     uuid        NOT NULL,
    consumer     varchar(64) NOT NULL,
    processed_at timestamptz NOT NULL,
    PRIMARY KEY (event_id, consumer)
);

-- in platform-service the purge runs as the platform itself (PLATFORM context)
CREATE POLICY outbox_platform_purge ON event_outbox FOR DELETE
    USING (current_setting('tiko.role', true) = 'PLATFORM' AND published_at IS NOT NULL);
