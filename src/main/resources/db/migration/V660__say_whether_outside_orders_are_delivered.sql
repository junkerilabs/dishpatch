-- KAN-446: an order read from an email goes into the restaurant's other till as it would from the
-- email itself, which also says whether a driver brings it. Every order so far says nothing of it.
ALTER TABLE orders ADD COLUMN external_delivered boolean NOT NULL DEFAULT false;
ALTER TABLE orders ADD CONSTRAINT ck_orders_external_delivered CHECK (
    external_id IS NOT NULL OR NOT external_delivered) NOT VALID;

-- KAN-449: the program beside that till has a switch for each way. Empty until it says something.
ALTER TABLE devices
    ADD COLUMN takes_orders boolean,
    ADD COLUMN orders_since timestamptz;
