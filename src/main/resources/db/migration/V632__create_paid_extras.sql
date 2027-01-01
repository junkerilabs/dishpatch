-- The paid extras a restaurant can have beside its locations' plans (KAN-412): its own customer
-- app, and at a location the till and the kitchen screen. Billing is manual, as it is for plans: an
-- operator records it, and nothing is charged by itself.

-- What each extra costs from now on. Restaurants that already have one keep the price they have.
CREATE TABLE extra_offers (
    id            uuid          NOT NULL,
    extra         text          NOT NULL,
    monthly_price numeric(10,2) NOT NULL,
    setup_fee     numeric(10,2) NOT NULL,
    currency      text          NOT NULL,
    trial_days    integer       NOT NULL DEFAULT 0,
    created_at    timestamptz   NOT NULL DEFAULT now(),
    updated_at    timestamptz   NOT NULL DEFAULT now(),
    version       bigint        NOT NULL DEFAULT 0,
    CONSTRAINT pk_extra_offers PRIMARY KEY (id),
    CONSTRAINT uq_extra_offers_extra UNIQUE (extra),
    CONSTRAINT ck_extra_offers_extra CHECK (extra IN ('CUSTOMER_APP', 'TILL', 'KITCHEN_SCREEN')),
    CONSTRAINT ck_extra_offers_monthly_price CHECK (monthly_price >= 0),
    CONSTRAINT ck_extra_offers_setup_fee CHECK (setup_fee >= 0),
    CONSTRAINT ck_extra_offers_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_extra_offers_trial_days CHECK (trial_days BETWEEN 0 AND 365),
    CONSTRAINT ck_extra_offers_version CHECK (version >= 0)
);

CREATE TRIGGER trg_extra_offers_set_updated_at
    BEFORE UPDATE ON extra_offers
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- First values only; operators change them in the console. The till and the kitchen screen have no
-- price yet.
INSERT INTO extra_offers (id, extra, monthly_price, setup_fee, currency)
VALUES (uuidv7(), 'CUSTOMER_APP', 149.00, 199.00, 'USD'),
       (uuidv7(), 'TILL', 0, 0, 'USD'),
       (uuidv7(), 'KITCHEN_SCREEN', 0, 0, 'USD');

-- An extra a restaurant has, or had: one row for as long as it is known, so the setup fee is
-- recorded once however often the extra stops and starts.
CREATE TABLE extra_subscriptions (
    id            uuid          NOT NULL,
    tenant_id     uuid          NOT NULL,
    extra         text          NOT NULL,
    location_id   uuid,
    status        text          NOT NULL,
    trial_ends_at timestamptz,
    paid_through  timestamptz,
    billed_from   timestamptz,
    canceled_at   timestamptz,
    currency      text          NOT NULL,
    monthly_price numeric(10,2) NOT NULL,
    setup_fee     numeric(10,2) NOT NULL,
    note          text,
    created_at    timestamptz   NOT NULL DEFAULT now(),
    updated_at    timestamptz   NOT NULL DEFAULT now(),
    version       bigint        NOT NULL DEFAULT 0,
    CONSTRAINT pk_extra_subscriptions PRIMARY KEY (id),
    CONSTRAINT uq_extra_subscriptions_tenant_id_location_id_extra
        UNIQUE NULLS NOT DISTINCT (tenant_id, location_id, extra),
    CONSTRAINT fk_extra_subscriptions_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_extra_subscriptions_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_extra_subscriptions_extra
        CHECK (extra IN ('CUSTOMER_APP', 'TILL', 'KITCHEN_SCREEN')),
    -- One app covers all of a restaurant's locations; the other two belong to one of them.
    CONSTRAINT ck_extra_subscriptions_location_id
        CHECK ((extra = 'CUSTOMER_APP') = (location_id IS NULL)),
    CONSTRAINT ck_extra_subscriptions_status
        CHECK (status IN ('TRIALING', 'ACTIVE', 'PAST_DUE', 'PAUSED', 'CANCELED')),
    CONSTRAINT ck_extra_subscriptions_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_extra_subscriptions_monthly_price CHECK (monthly_price >= 0),
    CONSTRAINT ck_extra_subscriptions_setup_fee CHECK (setup_fee >= 0),
    CONSTRAINT ck_extra_subscriptions_note CHECK (length(note) <= 500),
    CONSTRAINT ck_extra_subscriptions_version CHECK (version >= 0)
);

CREATE TRIGGER trg_extra_subscriptions_set_updated_at
    BEFORE UPDATE ON extra_subscriptions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('extra_subscriptions');

-- One row per change; never updated.
CREATE TABLE extra_subscription_events (
    id                 uuid          NOT NULL,
    tenant_id          uuid          NOT NULL,
    extra              text          NOT NULL,
    location_id        uuid,
    from_status        text,
    to_status          text          NOT NULL,
    from_monthly_price numeric(10,2),
    to_monthly_price   numeric(10,2) NOT NULL,
    note               text,
    operator_id        uuid          NOT NULL,
    created_at         timestamptz   NOT NULL DEFAULT now(),
    updated_at         timestamptz   NOT NULL DEFAULT now(),
    CONSTRAINT pk_extra_subscription_events PRIMARY KEY (id),
    CONSTRAINT fk_extra_subscription_events_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_extra_subscription_events_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id) REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_extra_subscription_events_extra
        CHECK (extra IN ('CUSTOMER_APP', 'TILL', 'KITCHEN_SCREEN')),
    CONSTRAINT ck_extra_subscription_events_note CHECK (length(note) <= 500)
);

-- Rows are never updated; the trigger keeps the shared audit-timestamp convention all the same.
CREATE TRIGGER trg_extra_subscription_events_set_updated_at
    BEFORE UPDATE ON extra_subscription_events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_extra_subscription_events_tenant_id_location_id
    ON extra_subscription_events (tenant_id, location_id, extra, created_at DESC);

CALL isolate_tenant_rows('extra_subscription_events');

-- Whoever is here already keeps what works today, at no charge: every restaurant its app, and every
-- location its till and kitchen screen. New ones start without, until an operator turns them on.
INSERT INTO extra_subscriptions
    (id, tenant_id, extra, location_id, status, currency, monthly_price, setup_fee)
SELECT uuidv7(), id, 'CUSTOMER_APP', NULL, 'ACTIVE', 'USD', 0, 0
  FROM tenants;

INSERT INTO extra_subscriptions
    (id, tenant_id, extra, location_id, status, currency, monthly_price, setup_fee)
SELECT uuidv7(), locations.tenant_id, extra, locations.id, 'ACTIVE', 'USD', 0, 0
  FROM locations
 CROSS JOIN (VALUES ('TILL'), ('KITCHEN_SCREEN')) AS both_extras (extra);
