-- Whether a location accepts new orders without staff (KAN-306): a card order once it is paid, any
-- other when it is placed. On for every existing and new location, the product owner's default
-- (Dec 24); a restaurant can turn it off per location.
ALTER TABLE locations ADD COLUMN auto_accept_orders boolean NOT NULL DEFAULT true;

-- Each order keeps the choice its location had when it was placed, so changing the setting affects
-- new orders only. Orders written before this change, or by the previous release, wait for staff.
ALTER TABLE orders ADD COLUMN auto_accept boolean NOT NULL DEFAULT false;
