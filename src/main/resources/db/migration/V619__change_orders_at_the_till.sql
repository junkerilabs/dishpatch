-- Orders that staff take at a till: changing one before it is paid, items that are not on the menu,
-- and cards taken on the restaurant's own card machine.

-- An item that staff name and price themselves has no menu item. The name and price are on the line
-- already, as for every line.
ALTER TABLE order_items ALTER COLUMN menu_item_id DROP NOT NULL;
ALTER TABLE sales_day_items ALTER COLUMN menu_item_id DROP NOT NULL;

-- What staff changed since the order was placed, and when. A line they take off stays as the record
-- of it and counts for nothing: only the kitchen and the audit log look at it again.
ALTER TABLE orders ADD COLUMN changed_at timestamptz;
ALTER TABLE order_items
    ADD COLUMN change text,
    ADD COLUMN changed_at timestamptz,
    ADD COLUMN quantity_before integer;

-- Every existing row passes the new checks, so nothing is checked now.
ALTER TABLE order_items ADD CONSTRAINT ck_order_items_change CHECK (
    change IN ('ADDED', 'CHANGED', 'REMOVED')
    AND (change IS NULL) = (changed_at IS NULL)
    AND (quantity_before IS NULL OR (change = 'CHANGED' AND quantity_before >= 1))) NOT VALID;

-- A card that staff charged on the restaurant's own machine is a payment without a provider's id,
-- like cash, but in no drawer. The reference is the last four digits or the slip's number, and too
-- short for a card's number.
ALTER TABLE payments ADD COLUMN card_reference text;
ALTER TABLE payments DROP CONSTRAINT ck_payments_provider;
ALTER TABLE payments ADD CONSTRAINT ck_payments_provider
    CHECK (provider IN ('STRIPE', 'CASH', 'CARD_MACHINE')) NOT VALID;
ALTER TABLE payments DROP CONSTRAINT ck_payments_cash;
ALTER TABLE payments ADD CONSTRAINT ck_payments_cash
    CHECK (CASE provider
                WHEN 'CASH'
                THEN external_id IS NULL AND taken_by IS NOT NULL AND device_id IS NOT NULL
                     AND drawer_session_id IS NOT NULL AND cash_given >= amount
                     AND cash_given IS NOT NULL
                WHEN 'CARD_MACHINE'
                THEN external_id IS NULL AND taken_by IS NOT NULL AND device_id IS NOT NULL
                     AND drawer_session_id IS NULL AND cash_given IS NULL
                ELSE external_id IS NOT NULL AND drawer_session_id IS NULL
                     AND cash_given IS NULL END) NOT VALID;
ALTER TABLE payments ADD CONSTRAINT ck_payments_card_reference
    CHECK (card_reference IS NULL
           OR (provider = 'CARD_MACHINE' AND card_reference ~ '^[A-Za-z0-9-]{1,10}$')) NOT VALID;

-- Given back on that machine: at a till, and out of no drawer.
ALTER TABLE refunds DROP CONSTRAINT ck_refunds_drawer_session_id;
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_drawer_session_id
    CHECK ((drawer_session_id IS NULL OR device_id IS NOT NULL)
           AND (device_id IS NULL OR external_id IS NULL)) NOT VALID;

ALTER TABLE orders DROP CONSTRAINT ck_orders_payment_method;
ALTER TABLE orders ADD CONSTRAINT ck_orders_payment_method
    CHECK (payment_method IN (
        'ONLINE', 'CASH_ON_PICKUP', 'CASH_ON_DELIVERY', 'CASH_AT_TILL', 'CARD_AT_TILL')) NOT VALID;
