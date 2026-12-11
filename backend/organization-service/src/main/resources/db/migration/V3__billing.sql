-- Billing: subscription, invoices, payments, signed provider events, status history,
-- notifications already sent, and the provider's own staff (SUPER_ADMIN, SUPPORT).
--
-- The organization keeps ONE status field (organization.status + suspension_reason). Only the
-- platform itself changes it, from the subscription: a trigger refuses any change of status,
-- reason, due date or plan made outside the PLATFORM context, whatever the code does.
-- Amounts are in minor units (centimes); NULL means "price to be confirmed" (plan prices are
-- not decided yet).

ALTER TABLE organization ADD COLUMN pending_plan_from date;
ALTER TABLE organization ADD COLUMN selection_required boolean NOT NULL DEFAULT false;
ALTER TABLE organization ADD CONSTRAINT organization_pending_plan_has_date
    CHECK ((pending_plan_code IS NULL) = (pending_plan_from IS NULL));

-- one row per organization: how it is billed
CREATE TABLE subscription (
    organization_id      uuid        PRIMARY KEY REFERENCES organization (id),
    provider             varchar(16) NOT NULL CHECK (provider IN ('FAKE', 'STRIPE')),
    cancel_at_period_end boolean     NOT NULL DEFAULT false,
    cancelled_on         date,
    -- last day of grace once the due date is missed; NULL = due date + the configured grace
    grace_until          date,
    -- creation time of the newest provider event applied: older events are stale
    last_event_at        timestamptz,
    purged_at            timestamptz,
    created_at           timestamptz NOT NULL
);

CREATE SEQUENCE invoice_number_seq;

CREATE TABLE invoice (
    id              uuid        PRIMARY KEY,
    organization_id uuid        NOT NULL REFERENCES organization (id),
    number          varchar(24) NOT NULL UNIQUE,
    kind            varchar(12) NOT NULL CHECK (kind IN ('FIRST_MONTH', 'MONTHLY', 'UPGRADE')),
    plan_code       varchar(32) NOT NULL REFERENCES plan (code),
    period_start    date        NOT NULL,
    period_end      date        NOT NULL,
    amount_minor    integer     CHECK (amount_minor >= 0),
    currency        char(3)     NOT NULL DEFAULT 'MAD',
    due_date        date        NOT NULL,
    status          varchar(8)  NOT NULL CHECK (status IN ('OPEN', 'PAID', 'VOID')),
    issued_at       timestamptz NOT NULL,
    paid_at         timestamptz,
    CONSTRAINT invoice_period CHECK (period_start <= period_end),
    CONSTRAINT invoice_paid_has_date CHECK ((status = 'PAID') = (paid_at IS NOT NULL))
);
CREATE INDEX invoice_organization ON invoice (organization_id, due_date);
-- one first-month and one monthly invoice per period at most (the daily job may run twice)
CREATE UNIQUE INDEX invoice_one_per_period ON invoice (organization_id, kind, period_start) WHERE kind <> 'UPGRADE';

-- one checkout. No card data, ever: the provider keeps it; we keep its reference only.
CREATE TABLE payment (
    id              uuid         PRIMARY KEY,
    organization_id uuid         NOT NULL REFERENCES organization (id),
    provider        varchar(16)  NOT NULL CHECK (provider IN ('FAKE', 'STRIPE')),
    provider_ref    varchar(255) UNIQUE,
    amount_minor    integer,
    currency        char(3)      NOT NULL DEFAULT 'MAD',
    status          varchar(10)  NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    created_at      timestamptz  NOT NULL,
    succeeded_at    timestamptz
);

CREATE TABLE payment_invoice (
    payment_id      uuid NOT NULL REFERENCES payment (id),
    invoice_id      uuid NOT NULL REFERENCES invoice (id),
    organization_id uuid NOT NULL REFERENCES organization (id),
    PRIMARY KEY (payment_id, invoice_id)
);

-- every signed provider event received, once (the event id is the provider's)
CREATE TABLE webhook_event (
    event_id         varchar(255) PRIMARY KEY,
    provider         varchar(16)  NOT NULL,
    type             varchar(80)  NOT NULL,
    event_created_at timestamptz  NOT NULL,
    received_at      timestamptz  NOT NULL,
    organization_id  uuid,
    outcome          varchar(24)  NOT NULL
        CHECK (outcome IN ('APPLIED', 'IGNORED_STALE', 'IGNORED_ALREADY_PAID', 'IGNORED_UNKNOWN_TYPE', 'IGNORED_NOT_PAID', 'IGNORED_UNKNOWN_PAYMENT'))
);

CREATE TABLE status_history (
    id              uuid        PRIMARY KEY,
    organization_id uuid        NOT NULL REFERENCES organization (id),
    at              timestamptz NOT NULL,
    event           varchar(32) NOT NULL,
    from_status     varchar(24) NOT NULL,
    from_reason     varchar(16),
    to_status       varchar(24) NOT NULL,
    to_reason       varchar(16),
    actor           varchar(120) NOT NULL
);
CREATE INDEX status_history_organization ON status_history (organization_id, at);

-- billing e-mails already sent, so a daily job run twice sends nothing twice
CREATE TABLE notification_log (
    organization_id uuid        NOT NULL REFERENCES organization (id),
    code            varchar(24) NOT NULL,
    ref             date        NOT NULL,
    sent_at         timestamptz NOT NULL,
    PRIMARY KEY (organization_id, code, ref)
);

-- the provider's own staff. They belong to no organization.
CREATE TABLE platform_staff (
    subject      varchar(64)  PRIMARY KEY,
    email        varchar(254) NOT NULL UNIQUE,
    display_name varchar(120) NOT NULL,
    role         varchar(16)  NOT NULL CHECK (role IN ('SUPER_ADMIN', 'SUPPORT')),
    created_at   timestamptz  NOT NULL
);

-- a platform-level audit line has no organization
ALTER TABLE audit_log ALTER COLUMN organization_id DROP NOT NULL;

-- ---------------------------------------------------------------- row-level security

DO $$
DECLARE
    t text;
BEGIN
    FOREACH t IN ARRAY ARRAY['subscription', 'invoice', 'payment', 'payment_invoice', 'webhook_event', 'status_history',
                             'notification_log', 'platform_staff'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', t);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', t);
    END LOOP;
    -- the PLATFORM context (billing, daily job, provider API) is set by platform-service code only;
    -- the gateway never produces it
    FOREACH t IN ARRAY ARRAY['organization', 'site', 'membership', 'membership_site', 'email_outbox', 'audit_log',
                             'subscription', 'invoice', 'payment', 'payment_invoice', 'webhook_event', 'status_history',
                             'notification_log', 'platform_staff'] LOOP
        EXECUTE format('CREATE POLICY platform_access ON %I USING (tiko_role() = ''PLATFORM'') WITH CHECK (tiko_role() = ''PLATFORM'')', t);
    END LOOP;
    -- members of the organization READ its billing; they never write it
    FOREACH t IN ARRAY ARRAY['subscription', 'invoice', 'payment', 'payment_invoice', 'status_history', 'notification_log'] LOOP
        EXECUTE format('CREATE POLICY tenant_read ON %I FOR SELECT USING (organization_id::text = tiko_org())', t);
    END LOOP;
END $$;

-- a platform staff member sees their own row (the gateway resolves their role that way)
CREATE POLICY own_row ON platform_staff FOR SELECT USING (subject = tiko_subject());

-- audit lines of the organization were readable by its members already (tenant_isolation); a
-- platform-level line (no organization) is readable in the PLATFORM context only.

-- ---------------------------------------------------------------- status guard

CREATE FUNCTION organization_billing_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    -- a database superuser (migrations, an operator, the tests' own back door) is not an application caller
    IF current_setting('is_superuser') = 'on' THEN
        RETURN NEW;
    END IF;
    IF tiko_role() IS DISTINCT FROM 'PLATFORM' AND (
           NEW.status IS DISTINCT FROM OLD.status
        OR NEW.suspension_reason IS DISTINCT FROM OLD.suspension_reason
        OR NEW.due_date IS DISTINCT FROM OLD.due_date
        OR NEW.plan_code IS DISTINCT FROM OLD.plan_code
        OR NEW.pending_plan_code IS DISTINCT FROM OLD.pending_plan_code
        OR NEW.pending_plan_from IS DISTINCT FROM OLD.pending_plan_from
        OR NEW.selection_required IS DISTINCT FROM OLD.selection_required) THEN
        RAISE EXCEPTION 'organization status, plan and due date are changed by the platform only'
            USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER organization_billing_guard BEFORE UPDATE ON organization
    FOR EACH ROW EXECUTE FUNCTION organization_billing_guard();

-- a new organization always starts PENDING_PAYMENT, whoever creates it
CREATE FUNCTION organization_starts_pending() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF current_setting('is_superuser') <> 'on' AND tiko_role() IS DISTINCT FROM 'PLATFORM' AND NEW.status <> 'PENDING_PAYMENT' THEN
        RAISE EXCEPTION 'a new organization starts PENDING_PAYMENT' USING ERRCODE = '42501';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER organization_starts_pending BEFORE INSERT ON organization
    FOR EACH ROW EXECUTE FUNCTION organization_starts_pending();
