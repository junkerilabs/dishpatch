-- Deliveries DoorDash's drivers make for a restaurant (KAN-150, KAN-151).

-- One per order, saved before DoorDash is asked. The id is the id DoorDash knows the delivery by, so
-- a booking whose answer was lost is found again, never made twice.
CREATE TABLE deliveries (
    id                uuid        NOT NULL,
    tenant_id         uuid        NOT NULL,
    location_id       uuid        NOT NULL,
    order_id          uuid        NOT NULL,
    status            text        NOT NULL,
    tracking_url      text,
    support_reference text,
    pickup_at         timestamptz,
    dropoff_at        timestamptz,
    -- What staff have to know or do; empty while all is well.
    problem           text,
    version           bigint      NOT NULL DEFAULT 0,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_deliveries PRIMARY KEY (id),
    CONSTRAINT fk_deliveries_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_deliveries_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_deliveries_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_deliveries_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_deliveries_tenant_id_order_id UNIQUE (tenant_id, order_id),
    CONSTRAINT ck_deliveries_status CHECK (status IN (
        'REQUESTED', 'WAITING_FOR_DRIVER', 'DRIVER_ASSIGNED', 'DRIVER_AT_PICKUP', 'PICKED_UP',
        'DRIVER_AT_DROPOFF', 'DELIVERED', 'CANCELLED', 'FAILED')),
    CONSTRAINT ck_deliveries_problem CHECK (length(problem) <= 1000)
);

CREATE TRIGGER trg_deliveries_set_updated_at
    BEFORE UPDATE ON deliveries
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_deliveries_tenant_id_location_id ON deliveries (tenant_id, location_id);

-- Each webhook DoorDash sent about a delivery, once. DoorDash gives its webhooks no id, so the
-- event's name and the time DoorDash made it stand for one.
CREATE TABLE delivery_events (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    delivery_id uuid        NOT NULL,
    name        text        NOT NULL,
    occurred_at timestamptz NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_delivery_events PRIMARY KEY (id),
    CONSTRAINT fk_delivery_events_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_delivery_events_tenant_id_delivery_id FOREIGN KEY (tenant_id, delivery_id)
        REFERENCES deliveries (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_delivery_events_tenant_id_delivery_id_name_occurred_at
        UNIQUE (tenant_id, delivery_id, name, occurred_at),
    CONSTRAINT ck_delivery_events_name CHECK (length(name) BETWEEN 1 AND 100)
);

CREATE TRIGGER trg_delivery_events_set_updated_at
    BEFORE UPDATE ON delivery_events
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Part of an order's history, which the application never deletes from (V545).
DO
$$
BEGIN
    EXECUTE format('REVOKE DELETE ON deliveries, delivery_events FROM %I', '${runtime_role}');
END
$$;
