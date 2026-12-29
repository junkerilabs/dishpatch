-- KAN-367: orders that staff take for a walk-in or a caller, and the paired till they took them on.
ALTER TABLE orders ADD COLUMN device_id uuid;

-- Every existing row passes these checks, so nothing is checked now.
ALTER TABLE orders ADD CONSTRAINT ck_orders_device_id
    CHECK (channel <> 'WEBSITE' OR device_id IS NULL) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT fk_orders_tenant_id_device_id
    FOREIGN KEY (tenant_id, device_id) REFERENCES devices (tenant_id, id)
    ON DELETE RESTRICT NOT VALID;

-- Built in one short scan while orders number in the thousands, like the one in V603.
CREATE INDEX ix_orders_tenant_id_device_id ON orders (tenant_id, device_id);

-- Someone at the counter gives a name, a phone number, both or neither. Every other order still
-- says who ordered it and how to reach them.
ALTER TABLE orders DROP CONSTRAINT ck_orders_customer;
ALTER TABLE orders ADD CONSTRAINT ck_orders_customer CHECK (
    channel = 'TILL'
    OR customer_id IS NOT NULL
    OR (guest_name IS NOT NULL AND guest_email IS NOT NULL AND guest_phone IS NOT NULL)
) NOT VALID;
