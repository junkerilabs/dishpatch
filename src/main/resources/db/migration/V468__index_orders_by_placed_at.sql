-- Order lists, newest first and paged by placed_at and id (KAN-97): an owner's list across every
-- location, one location's list and a customer's history. The V201 indexes stopped at placed_at,
-- so the id tie-break needed a sort; these end with id and replace them.
CREATE INDEX ix_orders_tenant_id_placed_at_id ON orders (tenant_id, placed_at DESC, id DESC);
CREATE INDEX ix_orders_tenant_id_location_id_placed_at_id
    ON orders (tenant_id, location_id, placed_at DESC, id DESC);
CREATE INDEX ix_orders_tenant_id_customer_id_placed_at_id
    ON orders (tenant_id, customer_id, placed_at DESC, id DESC);
DROP INDEX ix_orders_tenant_id_location_id_placed_at;
DROP INDEX ix_orders_tenant_id_customer_id_placed_at;
