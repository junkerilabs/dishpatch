-- Coupon use limits (KAN-103). The orders table kept the coupon id without a foreign key until the
-- coupon tables existed (V201, V207); now an order can only name a coupon of its own tenant.
ALTER TABLE orders
    ADD CONSTRAINT fk_orders_tenant_id_coupon_id FOREIGN KEY (tenant_id, coupon_id)
        REFERENCES coupons (tenant_id, id) ON DELETE RESTRICT;

CREATE INDEX ix_orders_tenant_id_coupon_id ON orders (tenant_id, coupon_id);
