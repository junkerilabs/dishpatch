-- The signup bonus the program offered when an order was placed (KAN-280), so changing the bonus
-- never changes what an order already placed will earn.
ALTER TABLE loyalty_orders ADD COLUMN signup_bonus integer NOT NULL DEFAULT 0;

-- Orders still to earn keep the bonus their program offers now, as they would have been paid.
UPDATE loyalty_orders
   SET signup_bonus = (SELECT s.signup_bonus
                         FROM loyalty_settings s
                        WHERE s.tenant_id = loyalty_orders.tenant_id)
 WHERE status = 'PLACED'
   AND EXISTS (SELECT 1 FROM loyalty_settings s WHERE s.tenant_id = loyalty_orders.tenant_id);

ALTER TABLE loyalty_orders
    ADD CONSTRAINT ck_loyalty_orders_signup_bonus CHECK (signup_bonus >= 0);
