-- The credit card surcharge on option 3 orders (KAN-238). Checkout keeps the rate it disclosed and
-- the food subtotal after discounts it applies to; once the card is known, before it is charged,
-- the order keeps the card's funding and the surcharge, which is zero for anything but a credit
-- card. The order's total includes the surcharge, so refunds and payment checks read one total.
ALTER TABLE orders ADD COLUMN surcharge_rate numeric(6, 5);
ALTER TABLE orders ADD COLUMN surcharge_base numeric(12, 2);
ALTER TABLE orders ADD COLUMN card_funding text;
ALTER TABLE orders ADD COLUMN credit_card_surcharge numeric(12, 2) NOT NULL DEFAULT 0;

ALTER TABLE orders DROP CONSTRAINT ck_orders_total;
ALTER TABLE orders ADD CONSTRAINT ck_orders_total
    CHECK (total = subtotal - discount + tax + restaurant_fee + delivery_fee + tip
        + online_ordering_fee + credit_card_surcharge);
ALTER TABLE orders ADD CONSTRAINT ck_orders_card_funding
    CHECK (card_funding IN ('CREDIT', 'DEBIT', 'PREPAID', 'UNKNOWN'));
-- A rate comes with its base, a surcharge only with an offered rate and a known card, and only a
-- credit card carries one.
ALTER TABLE orders ADD CONSTRAINT ck_orders_credit_card_surcharge
    CHECK ((surcharge_rate IS NULL) = (surcharge_base IS NULL)
        AND (surcharge_rate IS NULL OR (surcharge_rate > 0 AND surcharge_rate < 1
            AND surcharge_base >= 0))
        AND (card_funding IS NULL OR surcharge_rate IS NOT NULL)
        AND credit_card_surcharge >= 0
        AND (credit_card_surcharge = 0 OR card_funding = 'CREDIT'));
