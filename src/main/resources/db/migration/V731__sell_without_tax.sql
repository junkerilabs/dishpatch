-- KAN-491: an order for a buyer who is exempt from sales tax, such as a school or a church. Who it
-- was and the number of their certificate are kept for the restaurant's accountant. tax_rate stays
-- the location's, so the tax can be charged again.
ALTER TABLE orders
    ADD COLUMN tax_exempt_name text,
    ADD COLUMN tax_exempt_number text,
    ADD COLUMN tax_exempt_by uuid;

-- No row has one yet, so nothing is checked now.
ALTER TABLE orders ADD CONSTRAINT ck_orders_tax_exempt CHECK (
    num_nonnulls(tax_exempt_name, tax_exempt_number, tax_exempt_by) IN (0, 3)
    AND (tax_exempt_name IS NULL OR tax = 0)) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_tax_exempt_name
    CHECK (length(btrim(tax_exempt_name)) BETWEEN 1 AND 100) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_tax_exempt_number
    CHECK (length(btrim(tax_exempt_number)) BETWEEN 1 AND 40) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT fk_orders_tenant_id_tax_exempt_by
    FOREIGN KEY (tenant_id, tax_exempt_by) REFERENCES users (tenant_id, id)
    ON DELETE RESTRICT NOT VALID;

-- Orders number in the thousands, so this holds writes up for a moment only.
CREATE INDEX ix_orders_tenant_id_tax_exempt_by ON orders (tenant_id, tax_exempt_by);

-- A manager approves it. Every existing row passes, so nothing is checked now.
ALTER TABLE staff_approvals DROP CONSTRAINT ck_staff_approvals_action;
ALTER TABLE staff_approvals ADD CONSTRAINT ck_staff_approvals_action CHECK (
    action IN ('CANCEL_ORDER', 'DISCOUNT', 'CASH_DRAWER', 'CLOSE_DRAWER', 'REOPEN_DRAWER',
               'SERVICE_CHARGE', 'TAX_EXEMPT')) NOT VALID;
