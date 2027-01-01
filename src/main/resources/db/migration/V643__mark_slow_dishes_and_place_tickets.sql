-- KAN-452: dishes that take longer, and stations that start an order for later earlier when they
-- make one. A dish that says nothing itself follows its category.
ALTER TABLE menu_categories ADD COLUMN kitchen_slow boolean NOT NULL DEFAULT false;
ALTER TABLE menu_items ADD COLUMN kitchen_slow boolean;
ALTER TABLE kitchen_stations
    ADD COLUMN early_minutes integer NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_kitchen_stations_early_minutes
        CHECK (early_minutes BETWEEN 0 AND 120) NOT VALID;

-- KAN-453: the number an order has in another till it was copied to, and when each program that
-- brings orders from outside last said that it is running. Empty for a device that never did.
ALTER TABLE orders
    ADD COLUMN other_till_number text,
    ADD CONSTRAINT ck_orders_other_till_number
        CHECK (length(btrim(other_till_number)) BETWEEN 1 AND 40
               AND length(other_till_number) <= 40) NOT VALID;
ALTER TABLE devices ADD COLUMN heard_at timestamptz;

-- KAN-454: where a cook put a ticket on the board, in milliseconds since 1970 like the time it
-- would stand by otherwise. That time is kept beside it: once the order is for another time, the
-- ticket stands by that one again.
ALTER TABLE kitchen_tickets
    ADD COLUMN place numeric(18, 4),
    ADD COLUMN placed_over timestamptz,
    ADD CONSTRAINT ck_kitchen_tickets_place
        CHECK ((place IS NULL) = (placed_over IS NULL)) NOT VALID;
