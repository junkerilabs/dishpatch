-- Orders made somewhere else (KAN-432): in a marketplace, on an earlier website or on another till.
-- A program sends them, so the kitchen sees them beside the restaurant's own. The numbers V623 to
-- V625 are left to changes that are open now.

-- What the order is called there, which makes it unique, what people read, and how far the program
-- had read it when it last sent it. Every order so far was made here and passes the checks.
ALTER TABLE orders
    ADD COLUMN external_id text,
    ADD COLUMN external_number text,
    ADD COLUMN external_revision bigint;

ALTER TABLE orders DROP CONSTRAINT ck_orders_channel;
ALTER TABLE orders ADD CONSTRAINT ck_orders_channel
    CHECK (channel IN (
        'WEBSITE', 'TILL', 'APP', 'DOORDASH', 'GRUBHUB', 'OTHER_WEBSITE', 'OTHER_TILL')) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_external CHECK (
    (channel IN ('WEBSITE', 'TILL', 'APP')) = (external_id IS NULL)
    AND (external_id IS NULL) = (external_number IS NULL)
    AND (external_id IS NULL) = (external_revision IS NULL)
) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_external_id
    CHECK (length(external_id) BETWEEN 1 AND 100) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_external_number
    CHECK (length(btrim(external_number)) BETWEEN 1 AND 40 AND length(external_number) <= 40)
    NOT VALID;

-- However often an order is sent, there is one of it. No row has an external id yet, so the index
-- is empty and built in one short scan.
CREATE UNIQUE INDEX uq_orders_tenant_id_location_id_channel_external_id
    ON orders (tenant_id, location_id, channel, external_id)
    WHERE external_id IS NOT NULL;

-- Whoever sells the order knows the guest; the restaurant is told a name at most.
ALTER TABLE orders DROP CONSTRAINT ck_orders_customer;
ALTER TABLE orders ADD CONSTRAINT ck_orders_customer CHECK (
    channel = 'TILL'
    OR external_id IS NOT NULL
    OR customer_id IS NOT NULL
    OR (guest_name IS NOT NULL AND guest_email IS NOT NULL AND guest_phone IS NOT NULL)
) NOT VALID;

-- Such an order is paid where it was made. The money never passes through here. The three delivery
-- services are ways to pay at a till that V625 brings; the list names them so that it keeps them.
ALTER TABLE orders DROP CONSTRAINT ck_orders_payment_method;
ALTER TABLE orders ADD CONSTRAINT ck_orders_payment_method
    CHECK (payment_method IN (
        'ONLINE', 'CASH_ON_PICKUP', 'CASH_ON_DELIVERY', 'CASH_AT_TILL', 'CARD_AT_TILL',
        'GRUBHUB', 'DOORDASH', 'UBER_EATS', 'ELSEWHERE')) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_paid_elsewhere
    CHECK ((payment_method = 'ELSEWHERE') = (external_id IS NOT NULL)) NOT VALID;

ALTER TABLE sales_day_hours DROP CONSTRAINT ck_sales_day_hours_channel;
ALTER TABLE sales_day_hours ADD CONSTRAINT ck_sales_day_hours_channel
    CHECK (channel IN (
        'WEBSITE', 'TILL', 'APP', 'DOORDASH', 'GRUBHUB', 'OTHER_WEBSITE', 'OTHER_TILL')) NOT VALID;

-- The programs that send them: one beside another till, and one that reads order emails.
ALTER TABLE devices DROP CONSTRAINT ck_devices_kind;
ALTER TABLE devices ADD CONSTRAINT ck_devices_kind
    CHECK (kind IN ('TILL', 'KITCHEN', 'TILL_LINK', 'ORDER_READER')) NOT VALID;
ALTER TABLE device_pairing_codes DROP CONSTRAINT ck_device_pairing_codes_kind;
ALTER TABLE device_pairing_codes ADD CONSTRAINT ck_device_pairing_codes_kind
    CHECK (kind IN ('TILL', 'KITCHEN', 'TILL_LINK', 'ORDER_READER')) NOT VALID;
