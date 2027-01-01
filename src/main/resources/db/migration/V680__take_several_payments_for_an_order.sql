-- An order can be paid at the till in parts: half in cash and half on the card machine, or each
-- guest their own dishes. It can be changed after it was paid, with the rest to take or some to give
-- back, and a payment can carry a tip and be put right when staff recorded the wrong way to pay.
--
-- Each new check allows everything the old one did, so nothing is checked now.

-- What tills hold for an order while that is not the order's total: the parts paid so far, or what
-- was paid before staff changed the dishes. Zero on an order that nothing was paid on, and on one
-- that was paid in one go before this column existed.
ALTER TABLE orders
    ADD COLUMN till_paid numeric(12, 2) NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_orders_till_paid CHECK (till_paid >= 0) NOT VALID;

-- SPLIT is an order paid in more than one way.
ALTER TABLE orders DROP CONSTRAINT ck_orders_payment_method;
ALTER TABLE orders ADD CONSTRAINT ck_orders_payment_method
    CHECK (payment_method IN (
        'ONLINE', 'CASH_ON_PICKUP', 'CASH_ON_DELIVERY', 'CASH_AT_TILL', 'CARD_AT_TILL',
        'GRUBHUB', 'DOORDASH', 'UBER_EATS', 'ELSEWHERE', 'CUSTOM_TENDER', 'SPLIT')) NOT VALID;

-- The tip is part of the amount and only a card machine takes one. paid_items says which units of
-- which lines a guest paid for, by the line's id, when they paid for their own dishes. A payment that
-- puts another one right names it, and who did so; the one it replaces is CANCELED.
ALTER TABLE payments
    ADD COLUMN tip numeric(12, 2) NOT NULL DEFAULT 0,
    ADD COLUMN paid_items jsonb,
    ADD COLUMN corrects_id uuid,
    ADD COLUMN corrected_by uuid,
    ADD CONSTRAINT ck_payments_tip
        CHECK (tip = 0 OR (tip > 0 AND tip < amount AND provider = 'CARD_MACHINE')) NOT VALID,
    ADD CONSTRAINT ck_payments_paid_items CHECK (jsonb_typeof(paid_items) = 'object') NOT VALID,
    ADD CONSTRAINT ck_payments_corrects_id
        CHECK ((corrects_id IS NULL) = (corrected_by IS NULL)) NOT VALID,
    ADD CONSTRAINT fk_payments_tenant_id_corrects_id
        FOREIGN KEY (tenant_id, corrects_id) REFERENCES payments (tenant_id, id)
        ON DELETE RESTRICT NOT VALID,
    ADD CONSTRAINT fk_payments_tenant_id_corrected_by
        FOREIGN KEY (tenant_id, corrected_by) REFERENCES users (tenant_id, id)
        ON DELETE RESTRICT NOT VALID;

-- Payments number in the thousands, so these hold them up for one short scan.
CREATE INDEX ix_payments_tenant_id_corrects_id ON payments (tenant_id, corrects_id);
CREATE INDEX ix_payments_tenant_id_corrected_by ON payments (tenant_id, corrected_by);

-- A DIFFERENCE is money that went back because the order came to less, or because the guest paid
-- another way after all. The order's total already says so, so it is no refund of the order.
ALTER TABLE refunds DROP CONSTRAINT ck_refunds_kind;
ALTER TABLE refunds ADD CONSTRAINT ck_refunds_kind
    CHECK (kind IN ('FULL', 'AMOUNT', 'ITEMS', 'DIFFERENCE')) NOT VALID;

-- What tills took, for the sales report: each payment less the differences that went back on it.
CREATE VIEW till_payments WITH (security_invoker = true) AS
SELECT p.tenant_id,
       p.order_id,
       p.currency,
       p.provider AS paid_with,
       p.custom_tender_id,
       t.name AS custom_tender_name,
       p.amount - COALESCE(r.differences, 0) AS amount,
       p.tip,
       COALESCE(r.refunded, 0) AS refunded
  FROM payments p
  LEFT JOIN custom_tenders t
    ON t.tenant_id = p.tenant_id
   AND t.id = p.custom_tender_id
  LEFT JOIN LATERAL (SELECT SUM(CASE WHEN kind = 'DIFFERENCE' THEN amount ELSE 0 END)
                                AS differences,
                            SUM(CASE WHEN kind = 'DIFFERENCE' THEN 0 ELSE amount END) AS refunded
                       FROM refunds
                      WHERE refunds.tenant_id = p.tenant_id
                        AND refunds.payment_id = p.id
                        AND refunds.status = 'SUCCEEDED') r
    ON true
 WHERE p.status = 'SUCCEEDED'
   AND p.provider <> 'STRIPE';

-- Read-only for the application: V24's default privileges grant writes on every new relation.
DO
$$
BEGIN
    EXECUTE format('REVOKE INSERT, UPDATE, DELETE ON till_payments FROM %I', '${runtime_role}');
END
$$;
