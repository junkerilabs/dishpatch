-- KAN-366: orders to eat in, with their own last status, and what staff call an order by, such as a
-- table number. The checks only widen, so every existing row passes them and nothing is checked now.
ALTER TABLE orders ADD COLUMN label text;
ALTER TABLE orders ADD CONSTRAINT ck_orders_label
    CHECK (length(btrim(label)) BETWEEN 1 AND 40 AND length(label) <= 40) NOT VALID;

ALTER TABLE orders DROP CONSTRAINT ck_orders_fulfillment;
ALTER TABLE orders ADD CONSTRAINT ck_orders_fulfillment
    CHECK (fulfillment IN ('PICKUP', 'DELIVERY', 'FOR_HERE')) NOT VALID;
-- The website takes no orders to eat in.
ALTER TABLE orders ADD CONSTRAINT ck_orders_for_here
    CHECK (fulfillment <> 'FOR_HERE' OR channel <> 'WEBSITE') NOT VALID;

ALTER TABLE orders DROP CONSTRAINT ck_orders_status;
ALTER TABLE orders ADD CONSTRAINT ck_orders_status
    CHECK (status IN (
        'PENDING', 'CONFIRMED', 'PREPARING', 'READY_FOR_PICKUP', 'READY',
        'OUT_FOR_DELIVERY', 'PICKED_UP', 'DELIVERED', 'SERVED', 'CANCELLED')) NOT VALID;

ALTER TABLE order_status_history DROP CONSTRAINT ck_order_status_history_statuses;
ALTER TABLE order_status_history ADD CONSTRAINT ck_order_status_history_statuses
    CHECK (from_status IN (
        'PENDING', 'CONFIRMED', 'PREPARING', 'READY_FOR_PICKUP', 'READY',
        'OUT_FOR_DELIVERY', 'PICKED_UP', 'DELIVERED', 'SERVED', 'CANCELLED')
    AND to_status IN (
        'PENDING', 'CONFIRMED', 'PREPARING', 'READY_FOR_PICKUP', 'READY',
        'OUT_FOR_DELIVERY', 'PICKED_UP', 'DELIVERED', 'SERVED', 'CANCELLED')) NOT VALID;

-- As in V582, without the label too, which can be the guest's name.
CREATE OR REPLACE FUNCTION anonymized_order(placed jsonb) RETURNS jsonb
    LANGUAGE sql IMMUTABLE
    RETURN placed
        || jsonb_build_object('customer_id', NULL, 'guest_name', 'Removed',
                              'guest_email', 'removed@example.invalid',
                              'guest_phone', '+10000000000', 'special_instructions', NULL,
                              'label', NULL,
                              'delivery_instructions', NULL, 'delivery_line2', NULL)
        || CASE WHEN placed ->> 'delivery_line1' IS NULL THEN '{}'::jsonb
                ELSE jsonb_build_object('delivery_line1', 'Removed') END;

-- As in V582, with a served order archived like any other finished one. Its owner and who may run
-- it stay as they are.
CREATE OR REPLACE FUNCTION archive_orders(keep interval, batch integer, anonymize boolean)
    RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, public, pg_temp
AS
$$
DECLARE
    older_than constant timestamptz := archive_cutoff(keep, interval '4 years');
    chosen uuid[];
BEGIN
    -- A restoration waits until this batch is done, so it can't fall between choosing a record that
    -- may go again and removing it.
    LOCK TABLE archived_records IN SHARE ROW EXCLUSIVE MODE;
    SELECT array_agg(o.id) INTO chosen
      FROM (SELECT o.id
              FROM orders o
             WHERE o.placed_at < older_than
               AND o.status IN ('PICKED_UP', 'DELIVERED', 'SERVED', 'CANCELLED')
               AND NOT EXISTS (SELECT 1 FROM refunds r
                                WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id
                                  AND r.status = 'PENDING')
               AND NOT EXISTS (SELECT 1 FROM disputes d
                                WHERE d.tenant_id = o.tenant_id AND d.order_id = o.id
                                  AND d.closed_at IS NULL)
               -- Reports go on from the day's summary (V581) once its orders are gone.
               AND EXISTS (SELECT 1
                             FROM sales_days s
                             JOIN locations l ON l.tenant_id = s.tenant_id AND l.id = s.location_id
                            WHERE s.tenant_id = o.tenant_id AND s.location_id = o.location_id
                              AND s.day = CAST(o.placed_at AT TIME ZONE s.time_zone AS date)
                              AND s.time_zone = l.time_zone AND NOT s.stale)
               AND NOT EXISTS (SELECT 1 FROM archived_records a
                                WHERE a.id = o.id AND a.restored_until > now())
             ORDER BY o.placed_at
             LIMIT batch
               FOR UPDATE SKIP LOCKED) o;
    IF chosen IS NULL THEN
        RETURN 0;
    END IF;

    INSERT INTO archived_records AS a
           (id, tenant_id, kind, reference, occurred_at, anonymized, document)
    SELECT o.id, o.tenant_id, 'ORDER', o.order_number, o.placed_at, anonymize,
           jsonb_build_object(
               'orders', jsonb_build_array(
                   CASE WHEN anonymize THEN anonymized_order(to_jsonb(o)) ELSE to_jsonb(o) END),
               'order_items', (
                   SELECT jsonb_agg(CASE WHEN anonymize
                                         THEN to_jsonb(i) || '{"special_instructions": null}'
                                         ELSE to_jsonb(i) END)
                     FROM order_items i WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id),
               'order_item_modifiers', (
                   SELECT jsonb_agg(to_jsonb(m))
                     FROM order_items i
                     JOIN order_item_modifiers m
                       ON m.tenant_id = i.tenant_id AND m.order_item_id = i.id
                    WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id),
               'order_status_history', (
                   SELECT jsonb_agg(to_jsonb(h))
                     FROM order_status_history h
                    WHERE h.tenant_id = o.tenant_id AND h.order_id = o.id),
               'payments', (
                   SELECT jsonb_agg(to_jsonb(p))
                     FROM payments p WHERE p.tenant_id = o.tenant_id AND p.order_id = o.id),
               'refunds', (
                   SELECT jsonb_agg(to_jsonb(r))
                     FROM refunds r WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id),
               'refund_items', (
                   SELECT jsonb_agg(to_jsonb(ri))
                     FROM refunds r
                     JOIN refund_items ri ON ri.tenant_id = r.tenant_id AND ri.refund_id = r.id
                    WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id),
               'disputes', (
                   SELECT jsonb_agg(to_jsonb(d))
                     FROM disputes d WHERE d.tenant_id = o.tenant_id AND d.order_id = o.id),
               'deliveries', (
                   -- The tracking page shows where the guest lives.
                   SELECT jsonb_agg(CASE WHEN anonymize THEN to_jsonb(d) || '{"tracking_url": null}'
                                         ELSE to_jsonb(d) END)
                     FROM deliveries d WHERE d.tenant_id = o.tenant_id AND d.order_id = o.id),
               'delivery_events', (
                   SELECT jsonb_agg(to_jsonb(e))
                     FROM deliveries d
                     JOIN delivery_events e
                       ON e.tenant_id = d.tenant_id AND e.delivery_id = d.id
                    WHERE d.tenant_id = o.tenant_id AND d.order_id = o.id))
      FROM orders o
     WHERE o.id = ANY (chosen)
    -- An order that was restored and has run out its time is archived again as it is now.
    ON CONFLICT (id) DO UPDATE
       SET document = excluded.document,
           -- What was removed once stays removed, whatever the setting is by now.
           anonymized = a.anonymized OR excluded.anonymized,
           restored_until = NULL;

    DELETE FROM guest_order_links WHERE order_id = ANY (chosen);
    DELETE FROM print_jobs WHERE order_id = ANY (chosen);
    DELETE FROM order_status_history WHERE order_id = ANY (chosen);
    DELETE FROM disputes WHERE order_id = ANY (chosen);
    DELETE FROM delivery_events
     WHERE delivery_id IN (SELECT id FROM deliveries WHERE order_id = ANY (chosen));
    DELETE FROM deliveries WHERE order_id = ANY (chosen);
    DELETE FROM refund_items WHERE refund_id IN (SELECT id FROM refunds WHERE order_id = ANY (chosen));
    DELETE FROM refunds WHERE order_id = ANY (chosen);
    DELETE FROM payments WHERE order_id = ANY (chosen);
    DELETE FROM order_item_modifiers
     WHERE order_item_id IN (SELECT id FROM order_items WHERE order_id = ANY (chosen));
    DELETE FROM order_items WHERE order_id = ANY (chosen);
    -- A table made later that also points at orders refuses this and undoes the whole batch, so
    -- nothing of it is lost; RecordArchiveIT fails when one is added.
    DELETE FROM orders WHERE id = ANY (chosen);
    RETURN cardinality(chosen);
END
$$;
