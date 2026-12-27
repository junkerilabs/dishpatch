-- Daily sales per location, added up once so long reports need not read every order (KAN-186).
-- The orders stay the truth: a day is used only while its row in sales_days is not stale, and is
-- read from the orders otherwise.

-- How much of an order's discount came from the rewards program, for the order module's summaries
-- (ADR 0002). Nothing about the member.
CREATE VIEW loyalty_order_discounts AS
SELECT order_id,
       tenant_id,
       loyalty_discount
  FROM loyalty_orders;

-- Read-only for the application: V24's default privileges grant writes on every new relation.
DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON loyalty_order_discounts FROM %I',
                   '${runtime_role}');
END
$$;

CREATE TABLE sales_days (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    location_id uuid        NOT NULL,
    day         date        NOT NULL,
    -- The zone the day was cut in; after the location moves zones its days are added up again.
    time_zone   text        NOT NULL,
    -- True from a change to one of the day's orders until the day is added up again.
    stale       boolean     NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_sales_days PRIMARY KEY (id),
    CONSTRAINT uq_sales_days_tenant_id_location_id_day UNIQUE (tenant_id, location_id, day),
    CONSTRAINT fk_sales_days_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sales_days_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT
);

CREATE TRIGGER trg_sales_days_set_updated_at
    BEFORE UPDATE ON sales_days
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- What the orders placed in one local hour came to. An order counts as a sale unless it is
-- cancelled or its card payment never arrived.
CREATE TABLE sales_day_hours (
    id               uuid           NOT NULL,
    tenant_id        uuid           NOT NULL,
    location_id      uuid           NOT NULL,
    day              date           NOT NULL,
    hour_of_day      integer        NOT NULL,
    fulfillment      text           NOT NULL,
    payment_method   text           NOT NULL,
    currency         text           NOT NULL,
    orders           integer        NOT NULL,
    sales            numeric(14, 2) NOT NULL,
    food_sales       numeric(14, 2) NOT NULL,
    discount         numeric(14, 2) NOT NULL,
    loyalty_discount numeric(14, 2) NOT NULL,
    promo_orders     integer        NOT NULL,
    cancelled_orders integer        NOT NULL,
    cancelled_amount numeric(14, 2) NOT NULL,
    refunded         numeric(14, 2) NOT NULL,
    catering_orders  integer        NOT NULL,
    catering_sales   numeric(14, 2) NOT NULL,
    ready_orders     integer        NOT NULL,
    -- From placed to ready, added up, for orders for right away.
    ready_seconds    numeric(18, 6) NOT NULL,
    created_at       timestamptz    NOT NULL DEFAULT now(),
    updated_at       timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_sales_day_hours PRIMARY KEY (id),
    CONSTRAINT uq_sales_day_hours_cell UNIQUE
        (tenant_id, location_id, day, hour_of_day, fulfillment, payment_method, currency),
    CONSTRAINT fk_sales_day_hours_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sales_day_hours_tenant_id_location_id_day
        FOREIGN KEY (tenant_id, location_id, day)
        REFERENCES sales_days (tenant_id, location_id, day) ON DELETE CASCADE,
    CONSTRAINT ck_sales_day_hours_hour_of_day CHECK (hour_of_day BETWEEN 0 AND 23)
);

CREATE TRIGGER trg_sales_day_hours_set_updated_at
    BEFORE UPDATE ON sales_day_hours
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- What was sold of each menu item, under the name it had on the orders.
CREATE TABLE sales_day_items (
    id           uuid           NOT NULL,
    tenant_id    uuid           NOT NULL,
    location_id  uuid           NOT NULL,
    day          date           NOT NULL,
    currency     text           NOT NULL,
    menu_item_id uuid           NOT NULL,
    item_name    text           NOT NULL,
    last_sold    timestamptz    NOT NULL,
    sold         integer        NOT NULL,
    food_sales   numeric(14, 2) NOT NULL,
    created_at   timestamptz    NOT NULL DEFAULT now(),
    updated_at   timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_sales_day_items PRIMARY KEY (id),
    CONSTRAINT uq_sales_day_items_item UNIQUE
        (tenant_id, location_id, day, currency, menu_item_id, item_name),
    CONSTRAINT fk_sales_day_items_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_sales_day_items_tenant_id_location_id_day
        FOREIGN KEY (tenant_id, location_id, day)
        REFERENCES sales_days (tenant_id, location_id, day) ON DELETE CASCADE
);

CREATE TRIGGER trg_sales_day_items_set_updated_at
    BEFORE UPDATE ON sales_day_items
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();
