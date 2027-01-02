-- A refund takes back the share of an order's points that matches the share of its money (BR-015).
-- refunded_share is the part of the order's total that went back so far, 1 for all of it. Orders
-- refunded before lost all their points, whatever part of them was refunded.
ALTER TABLE loyalty_orders
    ADD COLUMN refunded_share numeric(11, 10) NOT NULL DEFAULT 0,
    ADD CONSTRAINT ck_loyalty_orders_refunded_share
        CHECK (refunded_share BETWEEN 0 AND 1) NOT VALID;

UPDATE loyalty_orders SET refunded_share = 1 WHERE status = 'REVERSED';

-- Several refunds may now each take a part of one earned row. Spent points still come back whole,
-- once.
DROP INDEX uq_loyalty_ledger_entries_tenant_id_reverses_entry_id;
CREATE UNIQUE INDEX uq_loyalty_ledger_entries_tenant_id_reverses_entry_id
    ON loyalty_ledger_entries (tenant_id, reverses_entry_id)
    WHERE entry_type = 'REDEEM_REVERSAL' AND reverses_entry_id IS NOT NULL;
