-- The plans a platform operator offers restaurants (KAN-162). Global, not tenant-owned. A plan
-- only names and prices what a location is on; nothing is enforced from it yet (KAN-83 dropped).
CREATE TABLE plans (
    id         uuid          NOT NULL,
    code       text          NOT NULL,
    name       text          NOT NULL,
    price      numeric(10,2) NOT NULL DEFAULT 0,
    currency   text          NOT NULL DEFAULT 'USD',
    trial_days integer       NOT NULL DEFAULT 0,
    active     boolean       NOT NULL DEFAULT true,
    created_at timestamptz   NOT NULL DEFAULT now(),
    updated_at timestamptz   NOT NULL DEFAULT now(),
    version    bigint        NOT NULL DEFAULT 0,
    CONSTRAINT pk_plans PRIMARY KEY (id),
    CONSTRAINT uq_plans_code UNIQUE (code),
    CONSTRAINT ck_plans_code CHECK (code ~ '^[a-z0-9]([a-z0-9-]{0,38}[a-z0-9])?$'),
    CONSTRAINT ck_plans_name CHECK (length(btrim(name)) BETWEEN 1 AND 80),
    CONSTRAINT ck_plans_price CHECK (price >= 0),
    CONSTRAINT ck_plans_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_plans_trial_days CHECK (trial_days BETWEEN 0 AND 365),
    CONSTRAINT ck_plans_version CHECK (version >= 0)
);

CREATE TRIGGER trg_plans_set_updated_at
    BEFORE UPDATE ON plans
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
