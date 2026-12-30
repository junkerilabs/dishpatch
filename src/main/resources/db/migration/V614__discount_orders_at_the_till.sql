-- KAN-376: what staff take off an order, and how much of it needs no manager.

-- A share of the food and drink, from 0, when every staff discount needs a manager, to 100. Only an
-- owner changes it.
ALTER TABLE locations
    ADD COLUMN staff_discount_limit numeric(5, 2) NOT NULL DEFAULT 0;
ALTER TABLE locations ADD CONSTRAINT ck_locations_staff_discount_limit
    CHECK (staff_discount_limit BETWEEN 0 AND 100);

-- Part of the order's discount, next to what a coupon took off. The percent is kept when staff
-- named one. Who gave it and who approved it are in the audit log.
ALTER TABLE orders
    ADD COLUMN staff_discount numeric(12, 2),
    ADD COLUMN staff_discount_percent numeric(5, 2),
    ADD COLUMN staff_discount_reason text,
    ADD COLUMN staff_discount_note text;

-- Every existing row passes the new checks, so nothing is checked now.
ALTER TABLE orders ADD CONSTRAINT ck_orders_staff_discount CHECK (
    (staff_discount IS NULL) = (staff_discount_reason IS NULL)
    AND (staff_discount IS NULL OR staff_discount BETWEEN 0 AND discount)
    AND (staff_discount IS NOT NULL
         OR (staff_discount_percent IS NULL AND staff_discount_note IS NULL))
    AND (staff_discount_percent IS NULL
         OR (staff_discount_percent > 0 AND staff_discount_percent <= 100))) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_staff_discount_reason CHECK (staff_discount_reason IN (
    'COMPLAINT', 'MISTAKE', 'LONG_WAIT', 'STAFF_MEAL', 'REGULAR_GUEST', 'PROMOTION', 'OTHER'))
    NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_staff_discount_note
    CHECK (length(btrim(staff_discount_note)) BETWEEN 1 AND 200) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_staff_discount_other
    CHECK (staff_discount_reason <> 'OTHER' OR staff_discount_note IS NOT NULL) NOT VALID;
