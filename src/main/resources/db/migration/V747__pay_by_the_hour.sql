-- KAN-513: what people earn by the hour, for a location's labor cost beside its sales.
--
-- A rate counts from a day until the next one begins. It is never changed: a correction replaces
-- it, and both stay with who set them and when. An amount is in the currency of the location where
-- somebody works. These are records of work, as time_entries are, so nothing cascades into them.
CREATE TABLE pay_rates (
    id          uuid           NOT NULL,
    tenant_id   uuid           NOT NULL,
    user_id     uuid           NOT NULL,
    starts_on   date           NOT NULL,
    hourly_rate numeric(12, 2) NOT NULL,
    set_by      uuid           NOT NULL,
    set_at      timestamptz    NOT NULL,
    -- Who took it back or put another in its place, and when. It counts no longer.
    ended_by    uuid,
    ended_at    timestamptz,
    created_at  timestamptz    NOT NULL DEFAULT now(),
    updated_at  timestamptz    NOT NULL DEFAULT now(),
    version     bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_pay_rates PRIMARY KEY (id),
    CONSTRAINT fk_pay_rates_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_pay_rates_tenant_id_user_id FOREIGN KEY (tenant_id, user_id)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_pay_rates_tenant_id_set_by FOREIGN KEY (tenant_id, set_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_pay_rates_tenant_id_ended_by FOREIGN KEY (tenant_id, ended_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_pay_rates_hourly_rate CHECK (hourly_rate > 0),
    CONSTRAINT ck_pay_rates_ended CHECK ((ended_by IS NULL) = (ended_at IS NULL))
);

CREATE TRIGGER trg_pay_rates_set_updated_at
    BEFORE UPDATE ON pay_rates
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- One rate for each day somebody's pay changes.
CREATE UNIQUE INDEX uq_pay_rates_tenant_id_user_id_starts_on
    ON pay_rates (tenant_id, user_id, starts_on)
    WHERE ended_at IS NULL;

CREATE INDEX ix_pay_rates_tenant_id_user_id ON pay_rates (tenant_id, user_id);
CREATE INDEX ix_pay_rates_tenant_id_set_by ON pay_rates (tenant_id, set_by);
CREATE INDEX ix_pay_rates_tenant_id_ended_by ON pay_rates (tenant_id, ended_by);

CALL isolate_tenant_rows('pay_rates');

DO
$$
BEGIN
    EXECUTE format('REVOKE DELETE ON pay_rates FROM %I', '${runtime_role}');
END
$$;

-- Whether an owner lets this manager see and set what people earn. Owners always may.
ALTER TABLE users
    ADD COLUMN sees_pay boolean NOT NULL DEFAULT false;
