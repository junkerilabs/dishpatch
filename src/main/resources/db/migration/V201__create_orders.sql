-- Order tables (KAN-92). An order keeps an exact record of what was sold: each line stores the item
-- name and prices as they were, and each chosen modifier its name and price, so later menu changes
-- never change a past order. Money is numeric(12,2) in the order's currency. Orders, their lines and
-- their history are financial records: nothing cascades into them and they are never deleted.

CREATE TABLE orders (
    id                    uuid           NOT NULL,
    tenant_id             uuid           NOT NULL,
    location_id           uuid           NOT NULL,
    order_number          text           NOT NULL,
    -- A signed-in customer, or a guest with contact details and no account (KAN-208).
    customer_id           uuid,
    guest_name            text,
    guest_email           text,
    guest_phone           text,
    fulfillment           text           NOT NULL,
    status                text           NOT NULL DEFAULT 'PENDING',
    payment_method        text           NOT NULL,
    payment_status        text           NOT NULL DEFAULT 'PENDING',
    currency              text           NOT NULL,
    tax_rate              numeric(6, 5)  NOT NULL,
    subtotal              numeric(12, 2) NOT NULL,
    discount              numeric(12, 2) NOT NULL DEFAULT 0,
    tax                   numeric(12, 2) NOT NULL,
    service_fee           numeric(12, 2) NOT NULL DEFAULT 0,
    delivery_fee          numeric(12, 2) NOT NULL DEFAULT 0,
    tip                   numeric(12, 2) NOT NULL DEFAULT 0,
    total                 numeric(12, 2) NOT NULL,
    refunded_amount       numeric(12, 2) NOT NULL DEFAULT 0,
    -- The coupon used, if any. The foreign key comes with the coupon tables (KAN-103).
    coupon_id             uuid,
    coupon_code           text,
    special_instructions  text,
    delivery_line1        text,
    delivery_line2        text,
    delivery_city         text,
    delivery_region       text,
    delivery_postal_code  text,
    delivery_country_code text,
    delivery_instructions text,
    placed_at             timestamptz    NOT NULL,
    created_at            timestamptz    NOT NULL DEFAULT now(),
    updated_at            timestamptz    NOT NULL DEFAULT now(),
    version               bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_orders PRIMARY KEY (id),
    CONSTRAINT fk_orders_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_orders_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_orders_tenant_id_customer_id FOREIGN KEY (tenant_id, customer_id)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_orders_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_orders_tenant_id_location_id_order_number UNIQUE (tenant_id, location_id, order_number),
    CONSTRAINT ck_orders_order_number CHECK (length(order_number) BETWEEN 1 AND 40),
    CONSTRAINT ck_orders_customer CHECK (
        customer_id IS NOT NULL
        OR (guest_name IS NOT NULL AND guest_email IS NOT NULL AND guest_phone IS NOT NULL)
    ),
    CONSTRAINT ck_orders_guest_name CHECK (length(btrim(guest_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_orders_guest_email CHECK (
        guest_email = lower(btrim(guest_email)) AND length(guest_email) BETWEEN 3 AND 254
    ),
    CONSTRAINT ck_orders_guest_phone CHECK (guest_phone ~ '^\+[1-9][0-9]{1,14}$'),
    CONSTRAINT ck_orders_fulfillment CHECK (fulfillment IN ('PICKUP', 'DELIVERY')),
    CONSTRAINT ck_orders_status CHECK (status IN (
        'PENDING', 'CONFIRMED', 'PREPARING', 'READY_FOR_PICKUP', 'READY', 'OUT_FOR_DELIVERY',
        'PICKED_UP', 'DELIVERED', 'CANCELLED'
    )),
    CONSTRAINT ck_orders_payment_method
        CHECK (payment_method IN ('ONLINE', 'CASH_ON_PICKUP', 'CASH_ON_DELIVERY')),
    CONSTRAINT ck_orders_payment_status CHECK (payment_status IN (
        'PENDING', 'PAID', 'FAILED', 'PARTIALLY_REFUNDED', 'REFUNDED'
    )),
    CONSTRAINT ck_orders_currency CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_orders_tax_rate CHECK (tax_rate BETWEEN 0 AND 1),
    CONSTRAINT ck_orders_amounts CHECK (
        subtotal >= 0 AND discount >= 0 AND discount <= subtotal AND tax >= 0
        AND service_fee >= 0 AND delivery_fee >= 0 AND tip >= 0
    ),
    -- The total is always the sum of the stored parts (BR-013, ADR 0017).
    CONSTRAINT ck_orders_total
        CHECK (total = subtotal - discount + tax + service_fee + delivery_fee + tip),
    CONSTRAINT ck_orders_refunded_amount CHECK (refunded_amount BETWEEN 0 AND total),
    CONSTRAINT ck_orders_coupon CHECK ((coupon_id IS NULL) = (coupon_code IS NULL)),
    CONSTRAINT ck_orders_coupon_code CHECK (length(coupon_code) BETWEEN 1 AND 50),
    CONSTRAINT ck_orders_special_instructions CHECK (length(special_instructions) <= 500),
    -- A delivery order has an address; a pickup order has none.
    CONSTRAINT ck_orders_delivery_address CHECK (
        (fulfillment = 'DELIVERY') = (delivery_line1 IS NOT NULL)
        AND (delivery_line1 IS NULL) = (delivery_city IS NULL)
        AND (delivery_line1 IS NULL) = (delivery_region IS NULL)
        AND (delivery_line1 IS NULL) = (delivery_postal_code IS NULL)
        AND (delivery_line1 IS NULL) = (delivery_country_code IS NULL)
    ),
    CONSTRAINT ck_orders_delivery_line1 CHECK (length(btrim(delivery_line1)) BETWEEN 1 AND 200),
    CONSTRAINT ck_orders_delivery_line2 CHECK (length(delivery_line2) <= 200),
    CONSTRAINT ck_orders_delivery_city CHECK (length(btrim(delivery_city)) BETWEEN 1 AND 100),
    CONSTRAINT ck_orders_delivery_region CHECK (length(btrim(delivery_region)) BETWEEN 1 AND 100),
    CONSTRAINT ck_orders_delivery_postal_code
        CHECK (length(btrim(delivery_postal_code)) BETWEEN 1 AND 20),
    CONSTRAINT ck_orders_delivery_country_code CHECK (delivery_country_code ~ '^[A-Z]{2}$'),
    CONSTRAINT ck_orders_delivery_instructions CHECK (length(delivery_instructions) <= 500),
    CONSTRAINT ck_orders_version CHECK (version >= 0)
);

CREATE TRIGGER trg_orders_set_updated_at
    BEFORE UPDATE ON orders
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The order list filters by location and status, newest first (KAN-97).
CREATE INDEX ix_orders_tenant_id_location_id_placed_at ON orders (tenant_id, location_id, placed_at DESC);
CREATE INDEX ix_orders_tenant_id_customer_id_placed_at ON orders (tenant_id, customer_id, placed_at DESC);
-- The abandoned order job reads unpaid online orders by age across tenants (KAN-108).
CREATE INDEX ix_orders_placed_at_unpaid_online ON orders (placed_at)
    WHERE status = 'PENDING' AND payment_method = 'ONLINE' AND payment_status IN ('PENDING', 'FAILED');

-- One line of an order, with the item and prices as they were when the order was placed.
CREATE TABLE order_items (
    id                   uuid           NOT NULL,
    tenant_id            uuid           NOT NULL,
    order_id             uuid           NOT NULL,
    line_number          integer        NOT NULL,
    menu_item_id         uuid           NOT NULL,
    item_name            text           NOT NULL,
    item_price           numeric(12, 2) NOT NULL,
    -- The item price plus every chosen modifier's price.
    unit_price           numeric(12, 2) NOT NULL,
    quantity             integer        NOT NULL,
    line_total           numeric(12, 2) NOT NULL,
    -- The line's share of the order's discount and tax (MoneyShares, ADR 0017).
    discount_share       numeric(12, 2) NOT NULL DEFAULT 0,
    tax_share            numeric(12, 2) NOT NULL DEFAULT 0,
    refunded_quantity    integer        NOT NULL DEFAULT 0,
    special_instructions text,
    created_at           timestamptz    NOT NULL DEFAULT now(),
    updated_at           timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_order_items PRIMARY KEY (id),
    CONSTRAINT fk_order_items_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_order_items_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_order_items_tenant_id_menu_item_id FOREIGN KEY (tenant_id, menu_item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_order_items_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_order_items_tenant_id_order_id_line_number UNIQUE (tenant_id, order_id, line_number),
    CONSTRAINT ck_order_items_line_number CHECK (line_number >= 1),
    CONSTRAINT ck_order_items_item_name CHECK (length(btrim(item_name)) BETWEEN 1 AND 150),
    CONSTRAINT ck_order_items_prices CHECK (item_price >= 0 AND unit_price >= item_price),
    CONSTRAINT ck_order_items_quantity CHECK (quantity BETWEEN 1 AND 50),
    CONSTRAINT ck_order_items_line_total CHECK (line_total = unit_price * quantity),
    CONSTRAINT ck_order_items_shares CHECK (
        discount_share BETWEEN 0 AND line_total AND tax_share >= 0
    ),
    CONSTRAINT ck_order_items_refunded_quantity CHECK (refunded_quantity BETWEEN 0 AND quantity),
    CONSTRAINT ck_order_items_special_instructions CHECK (length(special_instructions) <= 500)
);

CREATE TRIGGER trg_order_items_set_updated_at
    BEFORE UPDATE ON order_items
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_order_items_tenant_id_menu_item_id ON order_items (tenant_id, menu_item_id);

-- A modifier choice on an order line, with its name and price as they were.
CREATE TABLE order_item_modifiers (
    id                 uuid           NOT NULL,
    tenant_id          uuid           NOT NULL,
    order_item_id      uuid           NOT NULL,
    modifier_choice_id uuid           NOT NULL,
    group_name         text           NOT NULL,
    choice_name        text           NOT NULL,
    price_delta        numeric(12, 2) NOT NULL,
    created_at         timestamptz    NOT NULL DEFAULT now(),
    updated_at         timestamptz    NOT NULL DEFAULT now(),
    CONSTRAINT pk_order_item_modifiers PRIMARY KEY (id),
    CONSTRAINT fk_order_item_modifiers_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_order_item_modifiers_tenant_id_order_item_id FOREIGN KEY (tenant_id, order_item_id)
        REFERENCES order_items (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_order_item_modifiers_tenant_id_modifier_choice_id
        FOREIGN KEY (tenant_id, modifier_choice_id)
        REFERENCES menu_modifier_choices (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_order_item_modifiers_tenant_id_order_item_id_modifier_choice_id
        UNIQUE (tenant_id, order_item_id, modifier_choice_id),
    CONSTRAINT ck_order_item_modifiers_group_name CHECK (length(btrim(group_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_order_item_modifiers_choice_name CHECK (length(btrim(choice_name)) BETWEEN 1 AND 100),
    CONSTRAINT ck_order_item_modifiers_price_delta CHECK (price_delta >= 0)
);

CREATE TRIGGER trg_order_item_modifiers_set_updated_at
    BEFORE UPDATE ON order_item_modifiers
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_order_item_modifiers_tenant_id_modifier_choice_id
    ON order_item_modifiers (tenant_id, modifier_choice_id);

-- Every status change, written in the same transaction as the change (KAN-98).
CREATE TABLE order_status_history (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    order_id    uuid        NOT NULL,
    from_status text,
    to_status   text        NOT NULL,
    -- The user who made the change; empty for the system, such as the abandoned order job.
    changed_by  uuid,
    reason      text,
    changed_at  timestamptz NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_order_status_history PRIMARY KEY (id),
    CONSTRAINT fk_order_status_history_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_order_status_history_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_order_status_history_tenant_id_changed_by FOREIGN KEY (tenant_id, changed_by)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_order_status_history_statuses CHECK (
        from_status IN ('PENDING', 'CONFIRMED', 'PREPARING', 'READY_FOR_PICKUP', 'READY',
                        'OUT_FOR_DELIVERY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')
        AND to_status IN ('PENDING', 'CONFIRMED', 'PREPARING', 'READY_FOR_PICKUP', 'READY',
                          'OUT_FOR_DELIVERY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')
    ),
    CONSTRAINT ck_order_status_history_reason CHECK (length(reason) <= 500)
);

CREATE TRIGGER trg_order_status_history_set_updated_at
    BEFORE UPDATE ON order_status_history
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_order_status_history_tenant_id_order_id ON order_status_history (tenant_id, order_id);
CREATE INDEX ix_order_status_history_tenant_id_changed_by ON order_status_history (tenant_id, changed_by);

-- The last order number given out per location (KAN-94), raised with one atomic statement inside
-- the order transaction. last_issued_on is the location's local date when it was given out, so a
-- location that resets its numbers daily starts again at 1 on a new date.
CREATE TABLE order_number_sequences (
    id             uuid        NOT NULL,
    tenant_id      uuid        NOT NULL,
    location_id    uuid        NOT NULL,
    last_number    bigint      NOT NULL DEFAULT 0,
    last_issued_on date        NOT NULL,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_order_number_sequences PRIMARY KEY (id),
    CONSTRAINT fk_order_number_sequences_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_order_number_sequences_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_order_number_sequences_tenant_id_location_id UNIQUE (tenant_id, location_id),
    CONSTRAINT ck_order_number_sequences_last_number CHECK (last_number >= 0)
);

CREATE TRIGGER trg_order_number_sequences_set_updated_at
    BEFORE UPDATE ON order_number_sequences
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- Idempotency keys for order and payment requests (KAN-96). A key is scoped to its caller, so one
-- caller can never replay another's response. The response is kept until the key expires.
CREATE TABLE idempotency_keys (
    id              uuid        NOT NULL,
    tenant_id       uuid        NOT NULL,
    caller          text        NOT NULL,
    operation       text        NOT NULL,
    idempotency_key text        NOT NULL,
    request_hash    text        NOT NULL,
    status          text        NOT NULL DEFAULT 'IN_PROGRESS',
    response_status integer,
    response_body   jsonb,
    expires_at      timestamptz NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_idempotency_keys PRIMARY KEY (id),
    CONSTRAINT fk_idempotency_keys_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE CASCADE,
    CONSTRAINT uq_idempotency_keys_tenant_id_caller_operation_idempotency_key
        UNIQUE (tenant_id, caller, operation, idempotency_key),
    CONSTRAINT ck_idempotency_keys_caller CHECK (length(caller) BETWEEN 1 AND 200),
    CONSTRAINT ck_idempotency_keys_operation CHECK (operation IN ('CREATE_ORDER', 'CREATE_PAYMENT')),
    CONSTRAINT ck_idempotency_keys_idempotency_key
        CHECK (length(idempotency_key) BETWEEN 1 AND 255),
    CONSTRAINT ck_idempotency_keys_request_hash CHECK (request_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_idempotency_keys_status CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    CONSTRAINT ck_idempotency_keys_response CHECK (
        (status = 'COMPLETED') = (response_status IS NOT NULL)
        AND (response_status IS NULL OR response_status BETWEEN 100 AND 599)
    )
);

CREATE TRIGGER trg_idempotency_keys_set_updated_at
    BEFORE UPDATE ON idempotency_keys
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- The cleanup job removes expired keys across tenants.
CREATE INDEX ix_idempotency_keys_expires_at ON idempotency_keys (expires_at);
