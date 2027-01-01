-- Where the guest of an order from outside wants it, as that place writes it. The restaurant's own
-- deliveries keep their address in parts (V201), because a driver is booked with it; this one is
-- only read by staff. V630 to V641 are left to changes that are open now.
ALTER TABLE orders ADD COLUMN external_address text;
ALTER TABLE orders ADD CONSTRAINT ck_orders_external_address CHECK (
    external_address IS NULL
    OR (external_id IS NOT NULL AND length(btrim(external_address)) BETWEEN 1 AND 300
        AND length(external_address) <= 300)) NOT VALID;

-- As in V604, without that address too.
CREATE OR REPLACE FUNCTION anonymized_order(placed jsonb) RETURNS jsonb
    LANGUAGE sql IMMUTABLE
    RETURN placed
        || jsonb_build_object('customer_id', NULL, 'guest_name', 'Removed',
                              'guest_email', 'removed@example.invalid',
                              'guest_phone', '+10000000000', 'special_instructions', NULL,
                              'label', NULL,
                              'delivery_instructions', NULL, 'delivery_line2', NULL,
                              'external_address', NULL)
        || CASE WHEN placed ->> 'delivery_line1' IS NULL THEN '{}'::jsonb
                ELSE jsonb_build_object('delivery_line1', 'Removed') END;
