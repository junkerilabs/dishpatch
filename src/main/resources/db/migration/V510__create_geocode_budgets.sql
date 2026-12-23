-- Daily Google geocoding budgets (KAN-266): one row per tenant and day, one platform-wide row
-- per day, and one row per tenant, day and caller (kept only as a hash), so the public delivery
-- check cannot burn the shared Google quota and one caller asking for random addresses cannot
-- spend a restaurant's whole budget. Counts only move through conditional updates that refuse to
-- pass the configured budget.
CREATE TABLE geocode_budget_days (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    budget_day date        NOT NULL,
    calls      integer     NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version    bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_geocode_budget_days PRIMARY KEY (id),
    CONSTRAINT fk_geocode_budget_days_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_geocode_budget_days_tenant_id_budget_day UNIQUE (tenant_id, budget_day),
    CONSTRAINT ck_geocode_budget_days_calls CHECK (calls >= 0),
    CONSTRAINT ck_geocode_budget_days_version CHECK (version >= 0)
);

CREATE TRIGGER trg_geocode_budget_days_set_updated_at
    BEFORE UPDATE ON geocode_budget_days
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE geocode_budget_global_days (
    id         uuid        NOT NULL,
    budget_day date        NOT NULL,
    calls      integer     NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    version    bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_geocode_budget_global_days PRIMARY KEY (id),
    CONSTRAINT uq_geocode_budget_global_days_budget_day UNIQUE (budget_day),
    CONSTRAINT ck_geocode_budget_global_days_calls CHECK (calls >= 0),
    CONSTRAINT ck_geocode_budget_global_days_version CHECK (version >= 0)
);

CREATE TRIGGER trg_geocode_budget_global_days_set_updated_at
    BEFORE UPDATE ON geocode_budget_global_days
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE geocode_budget_caller_days (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    budget_day  date        NOT NULL,
    caller_hash varchar(64) NOT NULL,
    calls       integer     NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_geocode_budget_caller_days PRIMARY KEY (id),
    CONSTRAINT fk_geocode_budget_caller_days_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT uq_geocode_budget_caller_days_tenant_id_budget_day_caller_hash
        UNIQUE (tenant_id, budget_day, caller_hash),
    CONSTRAINT ck_geocode_budget_caller_days_caller_hash
        CHECK (caller_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_geocode_budget_caller_days_calls CHECK (calls >= 0),
    CONSTRAINT ck_geocode_budget_caller_days_version CHECK (version >= 0)
);

CREATE TRIGGER trg_geocode_budget_caller_days_set_updated_at
    BEFORE UPDATE ON geocode_budget_caller_days
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
