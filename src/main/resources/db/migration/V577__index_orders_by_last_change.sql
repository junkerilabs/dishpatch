-- A live order screen that connects again asks which of its location's orders changed since it left
-- (KAN-107).
CREATE INDEX ix_orders_tenant_id_location_id_updated_at ON orders (tenant_id, location_id, updated_at, id);
