-- Platform schema: organizations (paying clients), their sites, and memberships.
-- A fresh database holds reference data only (the plan table); no organization, site or user.

-- Plans. Limits are provisional (to be validated) and live here, never in code.
-- max_* NULL = unlimited. monthly_price_minor NULL = price to be confirmed.
CREATE TABLE plan (
    code                varchar(32) PRIMARY KEY,
    rank                smallint    NOT NULL UNIQUE,
    max_sites           integer,
    max_staff           integer,
    modules             text[]      NOT NULL,
    monthly_price_minor integer
);

INSERT INTO plan (code, rank, max_sites, max_staff, modules, monthly_price_minor) VALUES
    ('ESSENTIEL',   1, 1,    3,    '{}', NULL),
    ('PRO',         2, 3,    10,   '{MANAGER_ROLE,TICKET_TRANSFER,BRANDING,EXPORT,REMINDERS}', NULL),
    ('MULTI_SITES', 3, NULL, NULL, '{MANAGER_ROLE,TICKET_TRANSFER,BRANDING,EXPORT,REMINDERS,AUDIT}', NULL);

CREATE TABLE organization (
    id                 uuid         PRIMARY KEY,
    name               varchar(120) NOT NULL,
    type               varchar(16)  NOT NULL CHECK (type IN ('clinic', 'agency', 'counter')),
    plan_code          varchar(32)  NOT NULL REFERENCES plan (code),
    pending_plan_code  varchar(32)  REFERENCES plan (code),
    status             varchar(24)  NOT NULL
        CHECK (status IN ('PENDING_PAYMENT', 'ACTIVE', 'PAST_DUE', 'SUSPENDED', 'CANCELLED')),
    suspension_reason  varchar(16)  CHECK (suspension_reason IN ('UNPAID', 'MANUAL')),
    due_date           date,
    created_at         timestamptz  NOT NULL,
    CONSTRAINT organization_reason_only_when_suspended
        CHECK ((status = 'SUSPENDED') = (suspension_reason IS NOT NULL))
);

CREATE TABLE site (
    id              uuid         PRIMARY KEY,
    organization_id uuid         NOT NULL REFERENCES organization (id),
    name            varchar(120) NOT NULL,
    city            varchar(80)  NOT NULL,
    address         varchar(200) NOT NULL,
    short_name      varchar(3)   NOT NULL,
    color           varchar(16)  NOT NULL,
    tint            varchar(16)  NOT NULL,
    opens_at        time         NOT NULL,
    closes_at       time         NOT NULL,
    read_only       boolean      NOT NULL DEFAULT false,
    created_at      timestamptz  NOT NULL,
    CONSTRAINT site_hours CHECK (opens_at < closes_at)
);
CREATE INDEX site_organization ON site (organization_id);

-- One row per (user, organization). The user is a Keycloak account (user_subject); the role and
-- the sites live here, not in Keycloak.
CREATE TABLE membership (
    id              uuid         PRIMARY KEY,
    organization_id uuid         NOT NULL REFERENCES organization (id),
    user_subject    varchar(64)  NOT NULL,
    email           varchar(254) NOT NULL,
    display_name    varchar(120) NOT NULL,
    role            varchar(16)  NOT NULL CHECK (role IN ('AGENT', 'MANAGER', 'ORG_ADMIN')),
    active          boolean      NOT NULL DEFAULT true,
    read_only       boolean      NOT NULL DEFAULT false,
    email_verified  boolean      NOT NULL DEFAULT false,
    created_at      timestamptz  NOT NULL,
    CONSTRAINT membership_email_per_org UNIQUE (organization_id, email),
    CONSTRAINT membership_subject_per_org UNIQUE (organization_id, user_subject)
);
CREATE INDEX membership_subject ON membership (user_subject);

-- Explicit site assignment. An ORG_ADMIN gets a row for every site of the organization.
CREATE TABLE membership_site (
    membership_id   uuid NOT NULL REFERENCES membership (id) ON DELETE CASCADE,
    site_id         uuid NOT NULL REFERENCES site (id),
    organization_id uuid NOT NULL REFERENCES organization (id),
    PRIMARY KEY (membership_id, site_id)
);

-- E-mail verification. Only a hash of the token is stored.
CREATE TABLE email_verification (
    token_hash      varchar(64) PRIMARY KEY,
    membership_id   uuid        NOT NULL REFERENCES membership (id),
    organization_id uuid        NOT NULL REFERENCES organization (id),
    expires_at      timestamptz NOT NULL,
    used_at         timestamptz
);

-- The browser's handle on an unfinished signup (verify, pay, wait for activation) before login.
-- Only a hash of the token is stored.
CREATE TABLE signup_session (
    id              uuid        PRIMARY KEY,
    organization_id uuid        NOT NULL REFERENCES organization (id),
    token_hash      varchar(64) NOT NULL,
    expires_at      timestamptz NOT NULL
);

-- What the (simulated) e-mail sender "sent". A real sender replaces it behind EmailSender.
CREATE TABLE email_outbox (
    id              uuid         PRIMARY KEY,
    organization_id uuid         NOT NULL REFERENCES organization (id),
    recipient       varchar(254) NOT NULL,
    subject         varchar(200) NOT NULL,
    body            text         NOT NULL,
    created_at      timestamptz  NOT NULL
);

CREATE TABLE audit_log (
    id              uuid         PRIMARY KEY,
    organization_id uuid         NOT NULL REFERENCES organization (id),
    at              timestamptz  NOT NULL,
    actor           varchar(120) NOT NULL,
    code            varchar(48)  NOT NULL,
    detail          varchar(500) NOT NULL DEFAULT ''
);
CREATE INDEX audit_log_organization_at ON audit_log (organization_id, at DESC);
