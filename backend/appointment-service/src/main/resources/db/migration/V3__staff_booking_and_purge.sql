-- Staff book an appointment for a customer (by phone, at the desk): the customer's name, optional.
-- Never visible to the provider's staff: they have no organization, row-level security gives them nothing.
ALTER TABLE appointment ADD COLUMN customer_name varchar(120);

-- purge of a cancelled organization, asked by platform-service (SERVICE caller): that organization only
CREATE POLICY purge ON appointment
    USING (current_setting('tiko.role', true) = 'PURGE' AND organization_id = current_setting('tiko.org_id', true));
