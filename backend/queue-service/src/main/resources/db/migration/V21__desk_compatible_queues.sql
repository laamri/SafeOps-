ALTER TABLE agent_desk ADD COLUMN queue_ids bigint[] NOT NULL DEFAULT '{}';
