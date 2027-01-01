-- What a server sees of a table besides its order (KAN-485): since when the guests are here, who
-- serves them, what was taken out to them and whether they have the bill.
ALTER TABLE orders
    ADD COLUMN seated_at timestamptz,
    ADD COLUMN server_id uuid,
    ADD COLUMN billed_at timestamptz,
    ADD CONSTRAINT fk_orders_tenant_id_server_id FOREIGN KEY (tenant_id, server_id)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT NOT VALID;

ALTER TABLE order_items
    ADD COLUMN served_at timestamptz,
    ADD CONSTRAINT ck_order_items_served_at CHECK (served_at IS NULL OR NOT held) NOT VALID;

-- Built in this transaction, like those of V700.
CREATE INDEX ix_orders_tenant_id_server_id ON orders (tenant_id, server_id);

-- Guests who sit at a table and have not ordered yet, and a table that stands with another one for a
-- large group. Once they order, the order says who sits there; the rows of a table go when its
-- guests leave.
CREATE TABLE table_sittings (
    id              uuid        NOT NULL,
    tenant_id       uuid        NOT NULL,
    location_id     uuid        NOT NULL,
    table_id        uuid        NOT NULL,
    -- The table that this one stands with. Its guests are the other one's.
    joined_table_id uuid,
    guests          integer,
    label           text,
    server_id       uuid,
    seated_at       timestamptz NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_table_sittings PRIMARY KEY (id),
    CONSTRAINT uq_table_sittings_tenant_id_table_id UNIQUE (tenant_id, table_id),
    CONSTRAINT fk_table_sittings_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT fk_table_sittings_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_table_sittings_tenant_id_table_id FOREIGN KEY (tenant_id, table_id)
        REFERENCES dining_tables (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_table_sittings_tenant_id_joined_table_id
        FOREIGN KEY (tenant_id, joined_table_id)
        REFERENCES dining_tables (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_table_sittings_tenant_id_server_id FOREIGN KEY (tenant_id, server_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_table_sittings_joined_table_id CHECK (joined_table_id <> table_id),
    CONSTRAINT ck_table_sittings_guests CHECK (guests BETWEEN 1 AND 999),
    CONSTRAINT ck_table_sittings_label CHECK (length(btrim(label)) BETWEEN 1 AND 40)
);

CREATE TRIGGER trg_table_sittings_set_updated_at
    BEFORE UPDATE ON table_sittings
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The foreign keys.
CREATE INDEX ix_table_sittings_tenant_id_location_id ON table_sittings (tenant_id, location_id);
CREATE INDEX ix_table_sittings_tenant_id_joined_table_id
    ON table_sittings (tenant_id, joined_table_id);
CREATE INDEX ix_table_sittings_tenant_id_server_id ON table_sittings (tenant_id, server_id);

CALL isolate_tenant_rows('table_sittings');

-- What the owner wants asked when staff serve a table, and after how many minutes a table's time
-- turns yellow and red.
ALTER TABLE dining_setups
    ADD COLUMN asks_guests boolean NOT NULL DEFAULT true,
    ADD COLUMN seats_on boolean NOT NULL DEFAULT true,
    ADD COLUMN courses_on boolean NOT NULL DEFAULT true,
    ADD COLUMN long_after_minutes integer NOT NULL DEFAULT 60,
    ADD COLUMN too_long_after_minutes integer NOT NULL DEFAULT 90,
    ADD CONSTRAINT ck_dining_setups_minutes CHECK (
        long_after_minutes BETWEEN 1 AND 1440
        AND too_long_after_minutes > long_after_minutes AND too_long_after_minutes <= 1440);
