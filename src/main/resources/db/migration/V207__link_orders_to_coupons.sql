-- Coupon use limits (KAN-103). The orders table kept the coupon id without a foreign key until the
-- coupon tables existed (V201, V206); now an order can only name a coupon of its own tenant.
ALTER TABLE orders
    ADD CONSTRAINT fk_orders_tenant_id_coupon_id FOREIGN KEY (tenant_id, coupon_id)
        REFERENCES coupons (tenant_id, id) ON DELETE RESTRICT;

CREATE INDEX ix_orders_tenant_id_coupon_id ON orders (tenant_id, coupon_id);

-- What the order got off with the coupon, in the order's currency, so a coupon's reports add up
-- from its own uses (KAN-211). The table has no rows before this release.
ALTER TABLE coupon_redemptions
    ADD COLUMN discount numeric(12, 2) NOT NULL,
    ADD COLUMN currency text           NOT NULL,
    ADD CONSTRAINT ck_coupon_redemptions_discount CHECK (discount >= 0),
    ADD CONSTRAINT ck_coupon_redemptions_currency CHECK (currency ~ '^[A-Z]{3}$');
