-- KAN-506: names and phone numbers from outside are cleaned before staff see them. This keeps what
-- was really sent, where that is something else, so that a wrong one can be traced. Every order so
-- far keeps its name as it is. V643 to V647 are left to changes that are open now.
ALTER TABLE orders ADD COLUMN external_guest text;
ALTER TABLE orders ADD CONSTRAINT ck_orders_external_guest CHECK (
    external_guest IS NULL OR (external_id IS NOT NULL AND length(external_guest) BETWEEN 1 AND 200))
    NOT VALID;

-- As in V642, without what was sent too.
CREATE OR REPLACE FUNCTION anonymized_order(placed jsonb) RETURNS jsonb
    LANGUAGE sql IMMUTABLE
    RETURN placed
        || jsonb_build_object('customer_id', NULL, 'guest_name', 'Removed',
                              'guest_email', 'removed@example.invalid',
                              'guest_phone', '+10000000000', 'special_instructions', NULL,
                              'label', NULL,
                              'delivery_instructions', NULL, 'delivery_line2', NULL,
                              'external_address', NULL, 'external_guest', NULL)
        || CASE WHEN placed ->> 'delivery_line1' IS NULL THEN '{}'::jsonb
                ELSE jsonb_build_object('delivery_line1', 'Removed') END;
