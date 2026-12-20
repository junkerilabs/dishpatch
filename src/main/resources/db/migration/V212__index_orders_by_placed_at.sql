-- An owner's order list across every location, newest first, paged by placed_at and id (KAN-97).
-- Lists for one location and a customer's history use the indexes from V201.
CREATE INDEX ix_orders_tenant_id_placed_at_id ON orders (tenant_id, placed_at DESC, id DESC);
