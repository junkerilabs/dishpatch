-- Coupon tables (KAN-100). A coupon's code is matched without regard to case, so the unique index
-- is on lower(code). Amounts are numeric(12,2) in the currency of the order the coupon is used on.
--
-- A coupon can be limited to some locations, some customers, and some menu items or categories.
-- Each limit is one coupon_scopes row; a coupon with no rows of a kind is open for that kind.
--
-- uses_count is the number of uses held by orders, raised and lowered with one conditional
-- statement in the order transaction (KAN-103), so max_uses holds under concurrent checkouts.

CREATE TABLE coupons (
    id                    uuid           NOT NULL,
    tenant_id             uuid           NOT NULL,
    code                  text           NOT NULL,
    description           text,
    type                  text           NOT NULL,
    status                text           NOT NULL DEFAULT 'ACTIVE',
    -- PERCENTAGE: the share taken off, 0 to 100.
    percent_off           numeric(5, 2),
    -- FIXED_AMOUNT: the amount taken off. SPEND_X_GET_Y: the amount taken off once the eligible
    -- subtotal reaches minimum_spend.
    amount_off            numeric(12, 2),
    minimum_spend         numeric(12, 2),
    -- FREE_ITEM: one of this item is free, at its base price.
    free_item_id          uuid,
    maximum_discount      numeric(12, 2),
    -- The subtotal an order needs before the coupon applies at all.
    minimum_order         numeric(12, 2),
    valid_from            timestamptz    NOT NULL,
    valid_until           timestamptz,
    max_uses              integer,
    uses_count            integer        NOT NULL DEFAULT 0,
    -- 1 makes a one-time coupon. Any limit per customer needs a signed-in customer.
    max_uses_per_customer integer,
    first_order_only      boolean        NOT NULL DEFAULT false,
    created_at            timestamptz    NOT NULL DEFAULT now(),
    updated_at            timestamptz    NOT NULL DEFAULT now(),
    version               bigint         NOT NULL DEFAULT 0,
    CONSTRAINT pk_coupons PRIMARY KEY (id),
    CONSTRAINT fk_coupons_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_coupons_tenant_id_free_item_id FOREIGN KEY (tenant_id, free_item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT uq_coupons_tenant_id_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_coupons_code CHECK (length(code) BETWEEN 1 AND 50 AND code !~ '\s'),
    CONSTRAINT ck_coupons_description CHECK (length(description) <= 500),
    CONSTRAINT ck_coupons_type
        CHECK (type IN ('PERCENTAGE', 'FIXED_AMOUNT', 'SPEND_X_GET_Y', 'FREE_ITEM')),
    CONSTRAINT ck_coupons_status CHECK (status IN ('ACTIVE', 'INACTIVE')),
    CONSTRAINT ck_coupons_terms CHECK (
        CASE type
            WHEN 'PERCENTAGE' THEN percent_off IS NOT NULL AND amount_off IS NULL
                AND minimum_spend IS NULL AND free_item_id IS NULL
            WHEN 'FIXED_AMOUNT' THEN amount_off IS NOT NULL AND percent_off IS NULL
                AND minimum_spend IS NULL AND free_item_id IS NULL
            WHEN 'SPEND_X_GET_Y' THEN amount_off IS NOT NULL AND minimum_spend IS NOT NULL
                AND percent_off IS NULL AND free_item_id IS NULL
            ELSE free_item_id IS NOT NULL AND percent_off IS NULL AND amount_off IS NULL
                AND minimum_spend IS NULL
        END
    ),
    CONSTRAINT ck_coupons_percent_off CHECK (percent_off BETWEEN 0 AND 100),
    CONSTRAINT ck_coupons_amounts CHECK (
        amount_off >= 0 AND minimum_spend >= 0 AND maximum_discount >= 0 AND minimum_order >= 0
    ),
    CONSTRAINT ck_coupons_valid_until CHECK (valid_until > valid_from),
    CONSTRAINT ck_coupons_uses CHECK (
        max_uses >= 1 AND uses_count >= 0 AND (max_uses IS NULL OR uses_count <= max_uses)
    ),
    CONSTRAINT ck_coupons_max_uses_per_customer CHECK (max_uses_per_customer >= 1),
    CONSTRAINT ck_coupons_version CHECK (version >= 0)
);

CREATE TRIGGER trg_coupons_set_updated_at
    BEFORE UPDATE ON coupons
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE UNIQUE INDEX uq_coupons_tenant_id_lower_code ON coupons (tenant_id, lower(code));
CREATE INDEX ix_coupons_tenant_id_free_item_id ON coupons (tenant_id, free_item_id);

-- One limit on a coupon: the one column that matches the kind is set.
CREATE TABLE coupon_scopes (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    coupon_id   uuid        NOT NULL,
    kind        text        NOT NULL,
    location_id uuid,
    customer_id uuid,
    item_id     uuid,
    category_id uuid,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT pk_coupon_scopes PRIMARY KEY (id),
    CONSTRAINT fk_coupon_scopes_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_coupon_scopes_tenant_id_coupon_id FOREIGN KEY (tenant_id, coupon_id)
        REFERENCES coupons (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_coupon_scopes_tenant_id_location_id FOREIGN KEY (tenant_id, location_id)
        REFERENCES locations (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_coupon_scopes_tenant_id_customer_id FOREIGN KEY (tenant_id, customer_id)
        REFERENCES users (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_coupon_scopes_tenant_id_item_id FOREIGN KEY (tenant_id, item_id)
        REFERENCES menu_items (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_coupon_scopes_tenant_id_category_id FOREIGN KEY (tenant_id, category_id)
        REFERENCES menu_categories (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT uq_coupon_scopes_tenant_id_coupon_id_target UNIQUE NULLS NOT DISTINCT
        (tenant_id, coupon_id, location_id, customer_id, item_id, category_id),
    CONSTRAINT ck_coupon_scopes_kind CHECK (
        CASE kind
            WHEN 'LOCATION' THEN location_id IS NOT NULL AND customer_id IS NULL
                AND item_id IS NULL AND category_id IS NULL
            WHEN 'CUSTOMER' THEN customer_id IS NOT NULL AND location_id IS NULL
                AND item_id IS NULL AND category_id IS NULL
            WHEN 'ITEM' THEN item_id IS NOT NULL AND location_id IS NULL
                AND customer_id IS NULL AND category_id IS NULL
            WHEN 'CATEGORY' THEN category_id IS NOT NULL AND location_id IS NULL
                AND customer_id IS NULL AND item_id IS NULL
            ELSE false
        END
    )
);

CREATE TRIGGER trg_coupon_scopes_set_updated_at
    BEFORE UPDATE ON coupon_scopes
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_coupon_scopes_tenant_id_location_id ON coupon_scopes (tenant_id, location_id);
CREATE INDEX ix_coupon_scopes_tenant_id_customer_id ON coupon_scopes (tenant_id, customer_id);
CREATE INDEX ix_coupon_scopes_tenant_id_item_id ON coupon_scopes (tenant_id, item_id);
CREATE INDEX ix_coupon_scopes_tenant_id_category_id ON coupon_scopes (tenant_id, category_id);

-- One use of a coupon by an order. RESERVED while the order waits for payment, USED once paid,
-- RELEASED when the order is cancelled, abandoned or fully refunded (BR-014). Written in the order
-- transaction (KAN-103); read here to count a customer's uses. KAN-103 also adds the foreign key from
-- orders.coupon_id to coupons.
CREATE TABLE coupon_redemptions (
    id          uuid        NOT NULL,
    tenant_id   uuid        NOT NULL,
    coupon_id   uuid        NOT NULL,
    order_id    uuid        NOT NULL,
    customer_id uuid,
    status      text        NOT NULL DEFAULT 'RESERVED',
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     bigint      NOT NULL DEFAULT 0,
    CONSTRAINT pk_coupon_redemptions PRIMARY KEY (id),
    CONSTRAINT fk_coupon_redemptions_tenant_id FOREIGN KEY (tenant_id)
        REFERENCES tenants (id) ON DELETE RESTRICT,
    CONSTRAINT fk_coupon_redemptions_tenant_id_coupon_id FOREIGN KEY (tenant_id, coupon_id)
        REFERENCES coupons (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_coupon_redemptions_tenant_id_order_id FOREIGN KEY (tenant_id, order_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_coupon_redemptions_tenant_id_customer_id FOREIGN KEY (tenant_id, customer_id)
        REFERENCES users (tenant_id, id) ON DELETE RESTRICT,
    -- One coupon per order; coupons do not stack.
    CONSTRAINT uq_coupon_redemptions_tenant_id_order_id UNIQUE (tenant_id, order_id),
    CONSTRAINT ck_coupon_redemptions_status CHECK (status IN ('RESERVED', 'USED', 'RELEASED')),
    CONSTRAINT ck_coupon_redemptions_version CHECK (version >= 0)
);

CREATE TRIGGER trg_coupon_redemptions_set_updated_at
    BEFORE UPDATE ON coupon_redemptions
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE INDEX ix_coupon_redemptions_tenant_id_coupon_id_customer_id
    ON coupon_redemptions (tenant_id, coupon_id, customer_id);
CREATE INDEX ix_coupon_redemptions_tenant_id_customer_id
    ON coupon_redemptions (tenant_id, customer_id);
