-- KAN-499: an order whose dishes change is worked out again with the coupon it holds. The terms and
-- the dishes the coupon is for are kept with the use, as they were when the order got it, so a later
-- change of the coupon is only for later orders. No row changes: one from before has none, and reads
-- the coupon.
ALTER TABLE coupon_redemptions ADD COLUMN offer jsonb;
