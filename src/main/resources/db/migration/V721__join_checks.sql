-- Staff put two checks together: every dish goes to the other one, and this one is over without
-- being paid (KAN-489). It names where its dishes are. No foreign key: old orders are archived one
-- by one, and the other one may go first.
ALTER TABLE orders
    ADD COLUMN joined_into_id uuid,
    ADD CONSTRAINT ck_orders_joined_into_id
        CHECK (joined_into_id IS NULL OR (status = 'CANCELLED' AND joined_into_id <> id)) NOT VALID;
