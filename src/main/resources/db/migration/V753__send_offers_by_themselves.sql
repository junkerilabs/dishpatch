-- The emails a restaurant sends by itself (KAN-515 to KAN-518): one row for each kind its owner
-- saved. Without a row the email is off, with the words and offer it starts with.
CREATE TABLE automatic_emails (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    kind          text        NOT NULL,
    enabled       boolean     NOT NULL,
    -- Since when it is on. Nobody is written to about something that was before.
    enabled_at    timestamptz,
    subject       text        NOT NULL,
    message       text        NOT NULL,
    offer         text        NOT NULL,
    percent_off   numeric(5, 2),
    amount_off    numeric(12, 2),
    free_item_id  uuid,
    minimum_order numeric(12, 2),
    -- Days a code works: from the email on, or after the birthday.
    valid_days    integer     NOT NULL,
    -- WIN_BACK: days since the last order. BIRTHDAY: days before it. THANK_YOU: every how many
    -- orders. WELCOME: always 1, the day after the first order.
    after_count   integer     NOT NULL,
    remind        boolean     NOT NULL,
    include_past  boolean     NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_automatic_emails PRIMARY KEY (id),
    CONSTRAINT fk_automatic_emails_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_automatic_emails_tenant_id_free_item_id FOREIGN KEY (tenant_id, free_item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_automatic_emails_tenant_id_kind UNIQUE (tenant_id, kind),
    CONSTRAINT ck_automatic_emails_kind
        CHECK (kind IN ('WIN_BACK', 'BIRTHDAY', 'WELCOME', 'THANK_YOU')),
    CONSTRAINT ck_automatic_emails_enabled_at CHECK (NOT enabled OR enabled_at IS NOT NULL),
    CONSTRAINT ck_automatic_emails_subject CHECK (length(subject) BETWEEN 1 AND 150),
    CONSTRAINT ck_automatic_emails_message CHECK (length(message) BETWEEN 1 AND 1000),
    CONSTRAINT ck_automatic_emails_offer CHECK (
        CASE offer
            WHEN 'PERCENT_OFF' THEN percent_off > 0 AND percent_off <= 100
                AND amount_off IS NULL AND free_item_id IS NULL
            WHEN 'AMOUNT_OFF' THEN amount_off > 0 AND percent_off IS NULL AND free_item_id IS NULL
            WHEN 'FREE_DISH' THEN percent_off IS NULL AND amount_off IS NULL
            WHEN 'NONE' THEN percent_off IS NULL AND amount_off IS NULL AND free_item_id IS NULL
                AND minimum_order IS NULL
            ELSE false
        END
    ),
    CONSTRAINT ck_automatic_emails_minimum_order CHECK (minimum_order > 0),
    CONSTRAINT ck_automatic_emails_valid_days CHECK (valid_days BETWEEN 1 AND 365),
    CONSTRAINT ck_automatic_emails_after_count CHECK (after_count BETWEEN 1 AND 365),
    CONSTRAINT ck_automatic_emails_version CHECK (version >= 0)
);

CREATE TRIGGER trg_automatic_emails_set_updated_at
    BEFORE UPDATE ON automatic_emails
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_automatic_emails_tenant_id_free_item_id ON automatic_emails (tenant_id, free_item_id);

CALL isolate_tenant_rows('automatic_emails');

-- One email to one guest for one occasion, which the unique key takes once however often a day's
-- run is repeated. An occasion is the last order before a win-back, the year of a birthday, the
-- first order or the number of orders.
CREATE TABLE automatic_email_sends (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    kind        text        NOT NULL,
    email       text        NOT NULL,
    occasion    text        NOT NULL,
    -- BIRTHDAY only: the day, from which the days of its code count.
    birthday    date,
    location_id uuid        NOT NULL,
    status      text        NOT NULL,
    planned_at  timestamptz NOT NULL,
    sent_at     timestamptz,
    -- The guest's own code, what it gives in words and when it ends. Empty without an offer.
    coupon_id   uuid,
    code        text,
    offer       text,
    offer_rule  text,
    offer_ends  timestamptz,
    reminded_at timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_automatic_email_sends PRIMARY KEY (id),
    CONSTRAINT fk_automatic_email_sends_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_automatic_email_sends_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_automatic_email_sends_tenant_id_coupon_id FOREIGN KEY (tenant_id, coupon_id)
        REFERENCES coupons (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_automatic_email_sends_tenant_id_kind_email_occasion
        UNIQUE (tenant_id, kind, email, occasion),
    CONSTRAINT ck_automatic_email_sends_kind
        CHECK (kind IN ('WIN_BACK', 'BIRTHDAY', 'WELCOME', 'THANK_YOU')),
    CONSTRAINT ck_automatic_email_sends_status CHECK (status IN ('PLANNED', 'SENT', 'DROPPED')),
    CONSTRAINT ck_automatic_email_sends_sent_at CHECK (status <> 'SENT' OR sent_at IS NOT NULL),
    CONSTRAINT ck_automatic_email_sends_coupon CHECK (
        (coupon_id IS NULL AND code IS NULL AND offer_ends IS NULL)
        OR (coupon_id IS NOT NULL AND code IS NOT NULL AND offer IS NOT NULL AND offer_ends IS NOT NULL)
    ),
    CONSTRAINT ck_automatic_email_sends_version CHECK (version >= 0)
);

CREATE TRIGGER trg_automatic_email_sends_set_updated_at
    BEFORE UPDATE ON automatic_email_sends
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_automatic_email_sends_tenant_id_email ON automatic_email_sends (tenant_id, email);
CREATE INDEX ix_automatic_email_sends_tenant_id_location_id
    ON automatic_email_sends (tenant_id, location_id);
CREATE INDEX ix_automatic_email_sends_tenant_id_coupon_id
    ON automatic_email_sends (tenant_id, coupon_id);

CALL isolate_tenant_rows('automatic_email_sends');

-- The restaurant days whose guests were picked, so that each day is done once, and still done when
-- the server was away in the morning.
CREATE TABLE automatic_email_runs (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    run_on     date        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_automatic_email_runs PRIMARY KEY (id),
    CONSTRAINT fk_automatic_email_runs_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_automatic_email_runs_tenant_id_run_on UNIQUE (tenant_id, run_on)
);

CREATE TRIGGER trg_automatic_email_runs_set_updated_at
    BEFORE UPDATE ON automatic_email_runs
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('automatic_email_runs');
