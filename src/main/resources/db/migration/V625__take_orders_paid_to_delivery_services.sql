-- KAN-460: an order that the guest paid to Grubhub, DoorDash or Uber Eats, recorded at a till. The
-- service holds the money and pays the restaurant, so like a card on the restaurant's own machine it
-- is a payment without a provider's id and in no drawer. The reference is the service's own number of
-- the order.
--
-- Each new check allows everything the old one did, so nothing is checked now.
ALTER TABLE payments DROP CONSTRAINT ck_payments_provider;
ALTER TABLE payments ADD CONSTRAINT ck_payments_provider
    CHECK (provider IN (
        'STRIPE', 'CASH', 'CARD_MACHINE', 'GRUBHUB', 'DOORDASH', 'UBER_EATS')) NOT VALID;
ALTER TABLE payments DROP CONSTRAINT ck_payments_cash;
ALTER TABLE payments ADD CONSTRAINT ck_payments_cash
    CHECK (CASE provider
                WHEN 'CASH'
                THEN external_id IS NULL AND taken_by IS NOT NULL AND device_id IS NOT NULL
                     AND drawer_session_id IS NOT NULL AND cash_given >= amount
                     AND cash_given IS NOT NULL
                WHEN 'STRIPE'
                THEN external_id IS NOT NULL AND drawer_session_id IS NULL AND cash_given IS NULL
                ELSE external_id IS NULL AND taken_by IS NOT NULL AND device_id IS NOT NULL
                     AND drawer_session_id IS NULL AND cash_given IS NULL END) NOT VALID;
ALTER TABLE payments DROP CONSTRAINT ck_payments_card_reference;
ALTER TABLE payments ADD CONSTRAINT ck_payments_card_reference
    CHECK (card_reference IS NULL
           OR (provider = 'CARD_MACHINE' AND card_reference ~ '^[A-Za-z0-9-]{1,10}$')
           OR (provider IN ('GRUBHUB', 'DOORDASH', 'UBER_EATS')
               AND card_reference ~ '^[A-Za-z0-9#-]{1,20}$')) NOT VALID;

ALTER TABLE orders DROP CONSTRAINT ck_orders_payment_method;
ALTER TABLE orders ADD CONSTRAINT ck_orders_payment_method
    CHECK (payment_method IN (
        'ONLINE', 'CASH_ON_PICKUP', 'CASH_ON_DELIVERY', 'CASH_AT_TILL', 'CARD_AT_TILL',
        'GRUBHUB', 'DOORDASH', 'UBER_EATS')) NOT VALID;
