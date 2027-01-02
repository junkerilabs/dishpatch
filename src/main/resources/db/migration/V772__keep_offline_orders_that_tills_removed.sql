-- An order that a till took without a connection, that was refused when it was sent, and that a
-- manager then took off the till's list. The guest paid and left, so the day's report names it: no
-- order here ever will. Never changed.
CREATE TABLE removed_offline_orders (
    id            uuid           NOT NULL,
    tenant_id     uuid           NOT NULL,
    location_id   uuid           NOT NULL,
    device_id     uuid           NOT NULL,
    -- The till's own id of the order, which is reported once however often it is sent.
    till_order_id uuid           NOT NULL,
    number        text           NOT NULL,
    total         numeric(12, 2) NOT NULL,
    cash_taken    numeric(12, 2) NOT NULL,
    currency      text           NOT NULL,
    taken_at      timestamptz    NOT NULL,
    -- Why it was not taken in, as the till was told.
    refusal       text           NOT NULL,
    removed_by    uuid           NOT NULL,
    removed_at    timestamptz    NOT NULL,
    created_at    timestamptz    NOT NULL DEFAULT now(),
    updated_at    timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_removed_offline_orders PRIMARY KEY (id),
    CONSTRAINT fk_removed_offline_orders_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_removed_offline_orders_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_removed_offline_orders_tenant_id_removed_by FOREIGN KEY (tenant_id, removed_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_removed_offline_orders_tenant_id_till_order_id UNIQUE (tenant_id, till_order_id),
    CONSTRAINT ck_removed_offline_orders_number CHECK (length(btrim(number)) BETWEEN 1 AND 20),
    CONSTRAINT ck_removed_offline_orders_total CHECK (total >= 0),
    CONSTRAINT ck_removed_offline_orders_cash_taken CHECK (cash_taken >= 0),
    CONSTRAINT ck_removed_offline_orders_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_removed_offline_orders_refusal CHECK (length(btrim(refusal)) BETWEEN 1 AND 200)
);

CREATE TRIGGER trg_removed_offline_orders_set_updated_at
    BEFORE UPDATE ON removed_offline_orders
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_removed_offline_orders_tenant_id_location_id_taken_at
    ON removed_offline_orders (tenant_id, location_id, taken_at);
CREATE INDEX ix_removed_offline_orders_tenant_id_removed_by
    ON removed_offline_orders (tenant_id, removed_by);

CALL isolate_tenant_rows('removed_offline_orders');

DO
$$
BEGIN
    EXECUTE format('REVOKE DELETE ON removed_offline_orders FROM %I', '${runtime_role}');
END
$$;
