-- Staff put two checks together: every dish goes to the other one, and this one is over without
-- being paid (KAN-489). It names where its dishes are.
ALTER TABLE orders
    ADD COLUMN joined_into_id uuid,
    ADD CONSTRAINT fk_orders_tenant_id_joined_into_id FOREIGN KEY (tenant_id, joined_into_id)
        REFERENCES orders (tenant_id, id) ON DELETE RESTRICT NOT VALID,
    ADD CONSTRAINT ck_orders_joined_into_id
        CHECK (joined_into_id IS NULL OR (status = 'CANCELLED' AND joined_into_id <> id)) NOT VALID;

-- The foreign key. Built in this transaction: orders still number in the thousands.
CREATE INDEX ix_orders_tenant_id_joined_into_id ON orders (tenant_id, joined_into_id);
