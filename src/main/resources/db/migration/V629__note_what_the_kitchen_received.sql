-- KAN-462: where another till's program brings the orders to the kitchen, it says which ones are
-- there. A till warns about an order that the kitchen doesn't have. No row changes: the columns
-- start empty.
ALTER TABLE orders ADD COLUMN kitchen_received_at timestamptz;

-- When the program last said that it is running. Empty for a device that brings the kitchen nothing.
ALTER TABLE devices ADD COLUMN kitchen_link_at timestamptz;
