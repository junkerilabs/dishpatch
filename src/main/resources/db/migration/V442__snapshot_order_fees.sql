-- Each order keeps the fee values it was placed with (KAN-230), so a later change to the fee payer,
-- the location's plan or the processing rate never alters the order, its refunds or its
-- application fee. The online ordering fee is what the customer paid on top, shown as "Service
-- fee"; the Dishpatch fee is what Dishpatch takes as its application fee, zero when there is none.
ALTER TABLE orders ADD COLUMN online_ordering_fee numeric(12, 2) NOT NULL DEFAULT 0;
ALTER TABLE orders ADD COLUMN fee_payer text NOT NULL DEFAULT 'CUSTOMER_PLATFORM_FEE';
ALTER TABLE orders ADD COLUMN dishpatch_fee numeric(12, 2) NOT NULL DEFAULT 0;
-- Why the order owes no Dishpatch fee (CASH, ZERO_TOTAL or WAIVED by a monthly plan), or null.
ALTER TABLE orders ADD COLUMN no_dishpatch_fee_reason text;
-- The location's plan when the order was placed, or null when it had none.
ALTER TABLE orders ADD COLUMN plan_id uuid;
ALTER TABLE orders ADD COLUMN processing_rate numeric(6, 5) NOT NULL DEFAULT 0;
ALTER TABLE orders ADD COLUMN processing_fixed_fee numeric(12, 2) NOT NULL DEFAULT 0;
ALTER TABLE orders ADD COLUMN fee_base_total numeric(12, 2) NOT NULL DEFAULT 0;
ALTER TABLE orders ADD COLUMN estimated_processing_fee numeric(12, 2) NOT NULL DEFAULT 0;

-- Orders written before this change had no online fees, so their base total is their total.
UPDATE orders SET fee_base_total = total;

ALTER TABLE orders DROP CONSTRAINT ck_orders_total;
ALTER TABLE orders ADD CONSTRAINT ck_orders_total
    CHECK (total = subtotal - discount + tax + service_fee + delivery_fee + tip
        + online_ordering_fee);
ALTER TABLE orders ADD CONSTRAINT ck_orders_fee_base_total
    CHECK (fee_base_total = total - online_ordering_fee);
ALTER TABLE orders ADD CONSTRAINT ck_orders_fee_payer
    CHECK (fee_payer IN ('RESTAURANT', 'CUSTOMER_PLATFORM_FEE', 'CUSTOMER_ALL'));
ALTER TABLE orders ADD CONSTRAINT ck_orders_no_dishpatch_fee_reason
    CHECK (no_dishpatch_fee_reason IN ('CASH', 'ZERO_TOTAL', 'WAIVED'));
ALTER TABLE orders ADD CONSTRAINT ck_orders_dishpatch_fee
    CHECK (dishpatch_fee >= 0 AND (no_dishpatch_fee_reason IS NULL OR dishpatch_fee = 0));
ALTER TABLE orders ADD CONSTRAINT ck_orders_fees_not_negative
    CHECK (online_ordering_fee >= 0 AND processing_rate >= 0 AND processing_rate < 1
        AND processing_fixed_fee >= 0 AND estimated_processing_fee >= 0);
ALTER TABLE orders ADD CONSTRAINT fk_orders_plan_id FOREIGN KEY (plan_id)
    REFERENCES plans (id) ON DELETE RESTRICT;

CREATE INDEX ix_orders_plan_id ON orders (plan_id);
