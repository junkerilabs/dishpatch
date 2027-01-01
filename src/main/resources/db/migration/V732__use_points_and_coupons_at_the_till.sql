-- KAN-499: what a coupon and points or a reward took off an order that staff took. Until now only
-- orders from the website and the app used them, whose coupon_redemptions and loyalty_orders say it;
-- a till's order changes after it was placed, so it keeps both parts of its discount itself.
ALTER TABLE orders
    ADD COLUMN coupon_discount numeric(12, 2),
    ADD COLUMN loyalty_discount numeric(12, 2),
    ADD COLUMN loyalty_points integer,
    ADD COLUMN loyalty_reward text;

-- No row has one yet, so nothing is checked now.
ALTER TABLE orders ADD CONSTRAINT ck_orders_coupon_discount
    CHECK (coupon_discount IS NULL OR (coupon_discount >= 0 AND coupon_id IS NOT NULL)) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT ck_orders_loyalty_discount CHECK (
    num_nonnulls(loyalty_discount, loyalty_points) IN (0, 2)
    AND loyalty_discount >= 0
    AND loyalty_points > 0
    AND (loyalty_reward IS NULL OR loyalty_points IS NOT NULL)) NOT VALID;
