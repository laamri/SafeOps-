-- The customer may leave an e-mail when taking a ticket, for "bientôt votre tour" (REMINDERS module).
-- Only the organization's staff see it (row-level security); never the provider.
ALTER TABLE ticket ADD COLUMN customer_email varchar(254);
ALTER TABLE ticket ADD COLUMN soon_notified boolean NOT NULL DEFAULT false;
-- a transferred ticket remembers where it came from
ALTER TABLE ticket ADD COLUMN transferred_from bigint;
