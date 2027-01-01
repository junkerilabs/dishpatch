-- KAN-490: what staff take off one dish of an order: a percent, an amount, all of it, or down to a
-- price they type. Who gave it is kept for the sales report, for a whole order's discount too.
--
-- staff_discount is what came off the line, part of its discount_share. staff_discount_value is the
-- percent, the amount or the price of one, and nothing for a free dish. staff_discount_units is how
-- many of the dish it was given for: more of them added later cost what they always did.
ALTER TABLE order_items
    ADD COLUMN staff_discount numeric(12, 2),
    ADD COLUMN staff_discount_kind text,
    ADD COLUMN staff_discount_value numeric(12, 2),
    ADD COLUMN staff_discount_units integer,
    ADD COLUMN staff_discount_reason text,
    ADD COLUMN staff_discount_note text,
    ADD COLUMN staff_discount_by uuid;

-- No row has one yet, so nothing is checked now.
ALTER TABLE order_items ADD CONSTRAINT ck_order_items_staff_discount CHECK (
    num_nonnulls(staff_discount, staff_discount_kind, staff_discount_units,
                 staff_discount_reason, staff_discount_by) IN (0, 5)
    AND (staff_discount IS NULL OR staff_discount BETWEEN 0 AND line_total)
    AND (staff_discount_units IS NULL OR staff_discount_units > 0)
    AND (staff_discount IS NOT NULL OR staff_discount_note IS NULL)) NOT VALID;
ALTER TABLE order_items ADD CONSTRAINT ck_order_items_staff_discount_kind CHECK (
    (staff_discount_kind IS NULL AND staff_discount_value IS NULL)
    OR (staff_discount_kind = 'FREE' AND staff_discount_value IS NULL)
    OR (staff_discount_kind = 'PERCENT' AND staff_discount_value > 0
        AND staff_discount_value <= 100)
    OR (staff_discount_kind IN ('AMOUNT', 'PRICE') AND staff_discount_value > 0)) NOT VALID;
ALTER TABLE order_items ADD CONSTRAINT ck_order_items_staff_discount_reason CHECK (
    staff_discount_reason IN ('COMPLAINT', 'MISTAKE', 'LONG_WAIT', 'STAFF_MEAL', 'REGULAR_GUEST',
                              'PROMOTION', 'OTHER')) NOT VALID;
ALTER TABLE order_items ADD CONSTRAINT ck_order_items_staff_discount_note
    CHECK (length(btrim(staff_discount_note)) BETWEEN 1 AND 200) NOT VALID;
ALTER TABLE order_items ADD CONSTRAINT ck_order_items_staff_discount_other
    CHECK (staff_discount_reason <> 'OTHER' OR staff_discount_note IS NOT NULL) NOT VALID;

-- What came off the order's lines, part of its discount like staff_discount is. Orders from before
-- this don't say who gave their discount; the audit log does.
ALTER TABLE orders
    ADD COLUMN line_discounts numeric(12, 2) NOT NULL DEFAULT 0,
    ADD COLUMN staff_discount_by uuid;
ALTER TABLE orders ADD CONSTRAINT ck_orders_line_discounts
    CHECK (line_discounts BETWEEN 0 AND discount) NOT VALID;

ALTER TABLE order_items ADD CONSTRAINT fk_order_items_tenant_id_staff_discount_by
    FOREIGN KEY (tenant_id, staff_discount_by) REFERENCES users (tenant_id, id)
    ON DELETE RESTRICT NOT VALID;
ALTER TABLE orders ADD CONSTRAINT fk_orders_tenant_id_staff_discount_by
    FOREIGN KEY (tenant_id, staff_discount_by) REFERENCES users (tenant_id, id)
    ON DELETE RESTRICT NOT VALID;

-- Few rows have one, and orders number in the thousands, so these hold writes up for one short scan.
CREATE INDEX ix_order_items_tenant_id_staff_discount_by
    ON order_items (tenant_id, staff_discount_by) WHERE staff_discount_by IS NOT NULL;
CREATE INDEX ix_orders_tenant_id_staff_discount_by
    ON orders (tenant_id, staff_discount_by) WHERE staff_discount_by IS NOT NULL;
