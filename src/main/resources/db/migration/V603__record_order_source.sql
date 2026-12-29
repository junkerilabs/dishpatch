-- KAN-365: where an order came from, and the staff member who took it when one did. Every order so
-- far came from the website, and a constant default fills them in without rewriting the table. The
-- release before this one leaves the column out, so its orders are website orders too.
ALTER TABLE orders ADD COLUMN channel text NOT NULL DEFAULT 'WEBSITE';
ALTER TABLE orders ADD COLUMN taken_by uuid;

-- Every existing row passes these checks, so nothing is checked now.
ALTER TABLE orders ADD CONSTRAINT ck_orders_channel
    CHECK (channel IN ('WEBSITE', 'TILL', 'APP')) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_taken_by
    CHECK (channel <> 'WEBSITE' OR taken_by IS NULL) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT fk_orders_tenant_id_taken_by
    FOREIGN KEY (tenant_id, taken_by) REFERENCES users (tenant_id, id) ON DELETE RESTRICT NOT VALID;

-- Built in one short scan while orders number in the thousands (KAN-365).
CREATE INDEX ix_orders_tenant_id_taken_by ON orders (tenant_id, taken_by);
