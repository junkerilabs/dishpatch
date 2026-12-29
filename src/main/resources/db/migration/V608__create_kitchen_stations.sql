-- Which station of a location's kitchen makes each dish (KAN-369). A location without a row here has
-- no stations and works as before.
CREATE TABLE kitchen_setups (
    id                  uuid        NOT NULL,
    tenant_id           uuid        NOT NULL,
    location_id         uuid        NOT NULL,
    late_yellow_minutes integer     NOT NULL,
    late_red_minutes    integer     NOT NULL,
    changed_at          timestamptz NOT NULL,
    version             bigint      NOT NULL DEFAULT 0,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_kitchen_setups PRIMARY KEY (id),
    CONSTRAINT uq_kitchen_setups_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT fk_kitchen_setups_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_kitchen_setups_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_kitchen_setups_late CHECK (
        late_yellow_minutes >= 1 AND late_red_minutes > late_yellow_minutes
        AND late_red_minutes <= 240
    )
);

CREATE TRIGGER trg_kitchen_setups_set_updated_at
    BEFORE UPDATE ON kitchen_setups
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CALL isolate_tenant_rows('kitchen_setups');

-- A removed station keeps its row, because the orders it made name it.
CREATE TABLE kitchen_stations (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    name        text        NOT NULL,
    color       text        NOT NULL,
    sort_order  integer     NOT NULL,
    archived_at timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_kitchen_stations PRIMARY KEY (id),
    CONSTRAINT uq_kitchen_stations_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_kitchen_stations_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_kitchen_stations_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_kitchen_stations_name CHECK (length(btrim(name)) BETWEEN 1 AND 40),
    CONSTRAINT ck_kitchen_stations_color CHECK (color ~ '^#[0-9a-f]{6}$'),
    CONSTRAINT ck_kitchen_stations_sort_order CHECK (sort_order >= 0)
);

CREATE TRIGGER trg_kitchen_stations_set_updated_at
    BEFORE UPDATE ON kitchen_stations
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_kitchen_stations_tenant_id_location_id
    ON kitchen_stations (tenant_id, location_id);

CALL isolate_tenant_rows('kitchen_stations');

-- What a station makes at its location: a whole category, or one item, which wins over its
-- category's station. Each is made at one station at most.
CREATE TABLE station_assignments (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    station_id  uuid        NOT NULL,
    category_id uuid,
    item_id     uuid,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_station_assignments PRIMARY KEY (id),
    CONSTRAINT uq_station_assignments_tenant_id_location_id_category_id
        UNIQUE (tenant_id, location_id, category_id),
    CONSTRAINT uq_station_assignments_tenant_id_location_id_item_id
        UNIQUE (tenant_id, location_id, item_id),
    CONSTRAINT fk_station_assignments_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_station_assignments_tenant_id_location_id
        FOREIGN KEY (tenant_id, location_id) REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_station_assignments_tenant_id_station_id
        FOREIGN KEY (tenant_id, station_id)
        REFERENCES kitchen_stations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_station_assignments_tenant_id_category_id
        FOREIGN KEY (tenant_id, category_id)
        REFERENCES menu_categories (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_station_assignments_tenant_id_item_id
        FOREIGN KEY (tenant_id, item_id) REFERENCES menu_items (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_station_assignments_target CHECK (num_nonnulls(category_id, item_id) = 1)
);

CREATE TRIGGER trg_station_assignments_set_updated_at
    BEFORE UPDATE ON station_assignments
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign keys.
CREATE INDEX ix_station_assignments_tenant_id_station_id
    ON station_assignments (tenant_id, station_id);
CREATE INDEX ix_station_assignments_tenant_id_category_id
    ON station_assignments (tenant_id, category_id);
CREATE INDEX ix_station_assignments_tenant_id_item_id
    ON station_assignments (tenant_id, item_id);

CALL isolate_tenant_rows('station_assignments');

-- The station each line was sent to when the order was placed, with its name then. A later menu
-- change does not move a ticket that is already in the kitchen.
ALTER TABLE order_items
    ADD COLUMN station_id uuid,
    ADD COLUMN station_name text,
    ADD CONSTRAINT fk_order_items_tenant_id_station_id FOREIGN KEY (tenant_id, station_id)
        REFERENCES kitchen_stations (tenant_id, id) ON DELETE RESTRICT NOT VALID,
    ADD CONSTRAINT ck_order_items_station
        CHECK ((station_id IS NULL) = (station_name IS NULL)) NOT VALID;

-- Built in this transaction, which holds up orders for one short scan while lines number in the
-- thousands, like the indexes of V603 and V607.
CREATE INDEX ix_order_items_tenant_id_station_id ON order_items (tenant_id, station_id);
