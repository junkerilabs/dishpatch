-- What the kitchen did with each order (KAN-370): which lines are done, which stations finished
-- their part, and whether expo cleared the ticket. An order nobody touched yet has no rows here.
--
-- Every change first writes the order's row, so two screens working on one ticket wait for each
-- other, and its updated_at says when the ticket last changed.
--
-- These rows are no record to keep: archive_orders deletes an old order, and they go with it.
CREATE TABLE kitchen_tickets (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    order_id    uuid        NOT NULL,
    -- When expo cleared it.
    closed_at   timestamptz,
    -- Called back after the order was ready, handed over or cancelled, so it shows again.
    reopened    boolean     NOT NULL DEFAULT false,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_kitchen_tickets PRIMARY KEY (id),
    CONSTRAINT uq_kitchen_tickets_tenant_id_order_id UNIQUE (tenant_id, order_id),
    CONSTRAINT fk_kitchen_tickets_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_kitchen_tickets_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_kitchen_tickets_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_kitchen_tickets_closed_at CHECK (closed_at IS NULL OR NOT reopened)
);

CREATE TRIGGER trg_kitchen_tickets_set_updated_at
    BEFORE UPDATE ON kitchen_tickets
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- What changed lately at a location, for a screen that connects again and for the recall list.
CREATE INDEX ix_kitchen_tickets_tenant_id_location_id_updated_at
    ON kitchen_tickets (tenant_id, location_id, updated_at);

CALL isolate_tenant_rows('kitchen_tickets');

-- A station that finished its part of an order.
CREATE TABLE kitchen_bumps (
    id         uuid        NOT NULL,
    tenant_id  uuid        NOT NULL,
    order_id   uuid        NOT NULL,
    station_id uuid        NOT NULL,
    bumped_at  timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_kitchen_bumps PRIMARY KEY (id),
    CONSTRAINT uq_kitchen_bumps_tenant_id_order_id_station_id
        UNIQUE (tenant_id, order_id, station_id),
    CONSTRAINT fk_kitchen_bumps_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_kitchen_bumps_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_kitchen_bumps_tenant_id_station_id FOREIGN KEY (tenant_id, station_id)
        REFERENCES kitchen_stations (tenant_id, id) ON DELETE CASCADE
);

CREATE TRIGGER trg_kitchen_bumps_set_updated_at
    BEFORE UPDATE ON kitchen_bumps
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign key to stations.
CREATE INDEX ix_kitchen_bumps_tenant_id_station_id ON kitchen_bumps (tenant_id, station_id);

CALL isolate_tenant_rows('kitchen_bumps');

-- A line that a cook marked done.
CREATE TABLE kitchen_done_lines (
    id            uuid        NOT NULL,
    tenant_id     uuid        NOT NULL,
    order_id      uuid        NOT NULL,
    order_item_id uuid        NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_kitchen_done_lines PRIMARY KEY (id),
    CONSTRAINT uq_kitchen_done_lines_tenant_id_order_item_id UNIQUE (tenant_id, order_item_id),
    CONSTRAINT fk_kitchen_done_lines_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_kitchen_done_lines_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_kitchen_done_lines_tenant_id_order_item_id FOREIGN KEY (tenant_id, order_item_id)
        REFERENCES order_items (tenant_id, id) ON DELETE CASCADE
);

CREATE TRIGGER trg_kitchen_done_lines_set_updated_at
    BEFORE UPDATE ON kitchen_done_lines
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign key to orders.
CREATE INDEX ix_kitchen_done_lines_tenant_id_order_id ON kitchen_done_lines (tenant_id, order_id);

CALL isolate_tenant_rows('kitchen_done_lines');

-- The orders the kitchen works on now, a handful at a time. Built in one short scan while orders
-- number in the thousands, like the one in V603.
CREATE INDEX ix_orders_tenant_id_location_id_in_kitchen ON orders (tenant_id, location_id)
    WHERE status IN ('CONFIRMED', 'PREPARING');
