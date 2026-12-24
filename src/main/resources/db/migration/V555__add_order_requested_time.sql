-- Scheduled orders (KAN-298): the later time the customer asked for. NULL means as soon as
-- possible, which is every order placed before this column existed.
ALTER TABLE orders
    ADD COLUMN requested_time timestamptz,
    ADD CONSTRAINT ck_orders_requested_time CHECK (requested_time > placed_at);
